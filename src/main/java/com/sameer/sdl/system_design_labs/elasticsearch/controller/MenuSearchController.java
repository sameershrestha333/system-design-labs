package com.sameer.sdl.system_design_labs.elasticsearch.controller;

import com.sameer.sdl.system_design_labs.elasticsearch.service.MenuSearchService;
import org.springframework.context.annotation.Profile;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;

@RestController
@Profile("menu-search")
public class MenuSearchController {

    private final MenuSearchService menuSearch;

    public MenuSearchController(MenuSearchService menuSearch) {
        this.menuSearch = menuSearch;
    }

    @GetMapping("/api/menu/search")
    public List<String> search(@RequestParam(name = "q", defaultValue = "") String query) {
        return menuSearch.search(query);
    }
}