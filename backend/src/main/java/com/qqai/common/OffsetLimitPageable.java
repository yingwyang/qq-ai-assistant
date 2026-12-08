package com.qqai.common;

import org.springframework.data.domain.Pageable;
import org.springframework.data.domain.Sort;

/**
 * 只表达「偏移量 + 本页条数」的 {@link Pageable}。
 *
 * <p>为什么需要它：{@link org.springframework.data.domain.PageRequest#of(int, int)} 的偏移量恒等于
 * {@code page * size}，而分页接口为了用「多取 1 条」判断 {@code hasMore}，需要
 * {@code size = fetch + 1}。两者一乘，偏移量就变成 {@code page * (fetch + 1)}：
 * 每翻一页整体后移 1 行，深一页丢 1 条、第 N 页累计丢 N 条（2026-12-08 实测：680 条的群
 * 走 14 页只拿到 667 条）。
 *
 * <p>这里把偏移量和本页条数拆开：{@code offset} 由调用方按 {@code page * fetch} 算好，
 * {@code limit} 才是真正的 SQL LIMIT。
 */
public final class OffsetLimitPageable implements Pageable {

    private final long offset;
    private final int limit;
    private final Sort sort;

    public OffsetLimitPageable(long offset, int limit) {
        this(offset, limit, Sort.unsorted());
    }

    public OffsetLimitPageable(long offset, int limit, Sort sort) {
        if (offset < 0) {
            throw new IllegalArgumentException("offset 不能为负: " + offset);
        }
        if (limit < 1) {
            throw new IllegalArgumentException("limit 必须为正: " + limit);
        }
        this.offset = offset;
        this.limit = limit;
        this.sort = sort == null ? Sort.unsorted() : sort;
    }

    @Override
    public int getPageNumber() {
        return (int) (offset / limit);
    }

    @Override
    public int getPageSize() {
        return limit;
    }

    @Override
    public long getOffset() {
        return offset;
    }

    @Override
    public Sort getSort() {
        return sort;
    }

    @Override
    public Pageable next() {
        return new OffsetLimitPageable(offset + limit, limit, sort);
    }

    @Override
    public Pageable previousOrFirst() {
        return hasPrevious() ? new OffsetLimitPageable(Math.max(0, offset - limit), limit, sort) : first();
    }

    @Override
    public Pageable first() {
        return new OffsetLimitPageable(0, limit, sort);
    }

    @Override
    public Pageable withPage(int pageNumber) {
        if (pageNumber < 0) {
            throw new IllegalArgumentException("页码不能为负: " + pageNumber);
        }
        return new OffsetLimitPageable((long) pageNumber * limit, limit, sort);
    }

    @Override
    public boolean hasPrevious() {
        return offset > 0;
    }

    @Override
    public String toString() {
        return "OffsetLimitPageable(offset=" + offset + ", limit=" + limit + ")";
    }
}
