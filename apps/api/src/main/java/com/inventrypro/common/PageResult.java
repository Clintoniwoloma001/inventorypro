package com.inventrypro.common;

import java.util.List;

public record PageResult(List<Row> items, long total, int page, int size) {}
