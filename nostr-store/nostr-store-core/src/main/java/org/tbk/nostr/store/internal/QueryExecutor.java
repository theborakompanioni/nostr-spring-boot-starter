package org.tbk.nostr.store.internal;

import org.tbk.nostr.proto.Filter;
import org.tbk.nostr.store.CountResult;
import org.tbk.nostr.store.StoreConfig;
import org.tbk.nostr.store.StoredEvent;
import org.tbk.nostr.store.query.FilterMatcher;
import org.tbk.nostr.store.query.QueryPlan;
import org.tbk.nostr.store.query.QueryPlanner;
import org.tbk.nostr.store.spi.Range;
import org.tbk.nostr.store.spi.RangeQuery;
import org.tbk.nostr.store.spi.StoreConnection;
import org.tbk.nostr.store.spi.StoreDialect;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Runs the plans of the filters of a request and merges their results.
 */
final class QueryExecutor {
    // NIP-01: newest first, lowest id first on equal timestamps
    static final Comparator<StoredEvent> NIP01_ORDER = Comparator.comparingLong(StoredEvent::createdAt).reversed()
            .thenComparing(StoredEvent::id, Arrays::compareUnsigned);

    private final StoreDialect dialect;
    private final StoreConfig config;
    private final QueryPlanner planner;

    QueryExecutor(StoreDialect dialect, StoreConfig config) {
        this.dialect = dialect;
        this.config = config;
        this.planner = new QueryPlanner(config.maxLimit(), config.defaultLimit(), config.maxRanges());
    }

    List<QueryPlan> plan(Collection<Filter> filters) {
        return filters.stream().map(planner::plan).toList();
    }

    List<StoredEvent> query(StoreConnection c, List<QueryPlan> plans) {
        long now = config.now();
        long deadline = deadline();

        // each filter runs separately, the results are merged and de-duplicated by seq
        Map<Long, StoredEvent> distinct = new LinkedHashMap<>();
        for (QueryPlan plan : plans) {
            for (StoredEvent event : execute(c, plan, now, deadline)) {
                distinct.putIfAbsent(event.seq(), event);
            }
        }
        List<StoredEvent> events = new ArrayList<>(distinct.values());
        events.sort(NIP01_ORDER);
        return events;
    }

    private List<StoredEvent> execute(StoreConnection c, QueryPlan plan, long now, long deadline) {
        return switch (plan) {
            case QueryPlan.Empty ignored -> List.of();
            case QueryPlan.Ids ids -> byIds(c, ids, now).stream().limit(ids.limit()).toList();
            case QueryPlan.Ranges ranges -> {
                RangeQuery query = rangeQuery(c, ranges, now, deadline);
                if (query == null) {
                    yield List.of();
                }
                List<StoredEvent> events = dialect.selectRanges(c, query);
                yield config.strictTieOrder() && events.size() >= query.limit() ? cutByTieOrder(c, query, events) : events;
            }
        };
    }

    /**
     * Reads the oldest second of a full result again, and keeps its lowest ids.
     */
    private List<StoredEvent> cutByTieOrder(StoreConnection c, RangeQuery query, List<StoredEvent> events) {
        long boundary = events.stream().mapToLong(StoredEvent::createdAt).min().orElseThrow();
        RangeQuery boundaryQuery = new RangeQuery(query.driver(), query.ranges(), boundary, boundary,
                Math.max(query.limit(), config.maxLimit()), query.tagProbes(), query.authors(), query.now(), query.deadlineNanos());

        Map<Long, StoredEvent> result = new LinkedHashMap<>();
        events.stream().filter(it -> it.createdAt() > boundary).forEach(it -> result.put(it.seq(), it));
        dialect.selectRanges(c, boundaryQuery).stream()
                .sorted(NIP01_ORDER)
                .forEach(it -> result.putIfAbsent(it.seq(), it));
        return result.values().stream().limit(query.limit()).toList();
    }

    private List<StoredEvent> byIds(StoreConnection c, QueryPlan.Ids plan, long now) {
        return dialect.selectByIds(c, plan.ids()).stream()
                .filter(it -> !it.isExpired(now))
                .filter(it -> FilterMatcher.matches(it, plan.filter()))
                .sorted(NIP01_ORDER)
                .toList();
    }

    /**
     * @return {@code null} if there is nothing to read
     */
    private RangeQuery rangeQuery(StoreConnection c, QueryPlan.Ranges plan, long now, long deadline) {
        List<Range> ranges;
        if (plan.needsKindEnumeration()) {
            // not counted against the most ranges of a filter: what is stored must not decide whether it is answered
            ranges = dialect.enumerateKinds(c, plan.driver(), plan.keys(), deadline);
        } else {
            ranges = plan.ranges();
        }
        if (ranges.isEmpty() && plan.driver() != RangeQuery.Driver.TIME) {
            return null;
        }
        return new RangeQuery(plan.driver(), ranges, plan.since(), plan.until(), plan.limit(), plan.tagProbes(),
                plan.authors(), now, deadline);
    }

    CountResult count(StoreConnection c, List<QueryPlan> plans) {
        long now = config.now();
        long deadline = deadline();
        long count = 0;
        boolean approximate = plans.size() > 1;
        for (QueryPlan plan : plans) {
            switch (plan) {
                case QueryPlan.Empty ignored -> {
                }
                case QueryPlan.Ids ids -> count += byIds(c, ids, now).size();
                case QueryPlan.Ranges ranges -> {
                    RangeQuery query = rangeQuery(c, ranges, now, deadline);
                    if (query != null) {
                        count += dialect.countRanges(c, query);
                        // an event carrying several of the requested tag values is counted once per value
                        approximate |= ranges.driver() == RangeQuery.Driver.TAG && ranges.keys().size() > 1;
                    }
                }
            }
        }
        return new CountResult(count, approximate);
    }

    private long deadline() {
        return config.queryTimeoutMs() > 0 ? System.nanoTime() + config.queryTimeoutMs() * 1_000_000 : Long.MAX_VALUE;
    }
}
