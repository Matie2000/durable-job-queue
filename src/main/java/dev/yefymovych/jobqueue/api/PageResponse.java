package dev.yefymovych.jobqueue.api;

import java.util.List;

/** One page of a listing. {@code page} starts at 0. */
public record PageResponse<T>(List<T> items, int page, int size, long totalItems) {
}
