package ru.shortener.core;

public record Notice(long id, String code, String kind, long time, String message) {}
