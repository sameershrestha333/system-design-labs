package com.sameer.sdl.system_design_labs.elasticsearch.service;

import org.springframework.boot.CommandLineRunner;
import org.springframework.context.annotation.Profile;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.web.client.RestClient;
import tools.jackson.databind.JsonNode;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

@Service
@Profile("menu-search")
public class MenuSearchService implements CommandLineRunner {

    private static final Logger log = LoggerFactory.getLogger(MenuSearchService.class);

    private final JdbcTemplate jdbc;
    private final RestClient elasticsearch = RestClient.builder()
            .baseUrl("http://127.0.0.1:9200")
            .build();

    public MenuSearchService(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    @Override
    public void run(String... args) {
        boolean indexExists = elasticsearch.head()
                .uri("/menu-items")
                .exchange((request, response) -> {
                    if (response.getStatusCode().value() == 404) {
                        return false;
                    }
                    if (response.getStatusCode().is2xxSuccessful()) {
                        return true;
                    }
                    throw new IllegalStateException(
                            "Could not check menu index: " + response.getStatusCode());
                });

        if (!indexExists) {
            elasticsearch.put()
                    .uri("/menu-items")
                    .body(Map.of("mappings", Map.of("properties",
                            Map.of("name", Map.of("type", "search_as_you_type")))))
                    .retrieve()
                    .toBodilessEntity();
        }

        var products = jdbc.query("""
                SELECT id, name
                FROM kskdb.products
                WHERE id IN (9101, 9102, 9103)
                """, (rs, rowNum) -> new Product(
                rs.getLong("id"), rs.getString("name")));

        for (var product : products) {
            elasticsearch.put()
                    .uri("/menu-items/_doc/{id}?refresh=wait_for", product.id())
                    .body(Map.of("name", product.name()))
                    .retrieve()
                    .toBodilessEntity();
        }
        log.info("run: Indexed {} products in menu-items.", products.size());
    }

    public List<String> search(String text) {
        if (text.isBlank()) {
            return List.of();
        }

        var query = text.strip();
        var matches = findNames(Map.of("multi_match", Map.of(
                "query", query,
                "type", "bool_prefix",
                "fields", List.of("name", "name._2gram", "name._3gram"))));

        if (!matches.isEmpty()) {
            log.info("search: Autocomplete found {} menu items.", matches.size());
            return matches;
        }

        var fuzzyMatches = findNames(Map.of("match", Map.of("name", Map.of(
                "query", query,
                "fuzziness", "AUTO"))));

        log.info("search: Autocomplete found no matches. Fuzzy search found {} menu items.",
                fuzzyMatches.size());
        return fuzzyMatches;
    }

    private List<String> findNames(Map<String, Object> query) {
        var response = elasticsearch.post()
                .uri("/menu-items/_search")
                .body(Map.of("size", 5, "query", query))
                .retrieve()
                .body(JsonNode.class);

        var names = new ArrayList<String>();
        for (var hit : response.path("hits").path("hits")) {
            names.add(hit.path("_source").path("name").asText());
        }
        return names;
    }

    private record Product(long id, String name) {
    }
}