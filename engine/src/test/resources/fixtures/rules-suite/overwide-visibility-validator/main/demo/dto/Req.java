package demo.dto;

import demo.validation.NotBlankIfNotNull;

public record Req(@NotBlankIfNotNull String name) {}
