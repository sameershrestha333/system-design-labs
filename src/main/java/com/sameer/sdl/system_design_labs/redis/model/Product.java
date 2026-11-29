package com.sameer.sdl.system_design_labs.redis.model;

import java.io.Serializable;

public record Product (long id, String name) implements Serializable {
}
