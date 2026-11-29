package com.taskflow.specification;

import com.taskflow.entity.Task;
import com.taskflow.enums.TaskPriority;
import jakarta.persistence.criteria.CriteriaBuilder;
import jakarta.persistence.criteria.Expression;
import jakarta.persistence.criteria.Order;
import jakarta.persistence.criteria.Path;
import jakarta.persistence.criteria.Predicate;
import jakarta.persistence.criteria.Root;
import org.springframework.data.jpa.domain.Specification;

import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

/**
 * Builds the database-level WHERE and ORDER BY clauses for task listing.
 * Filtering and sorting always happen in PostgreSQL, never in application memory.
 */
public final class TaskSpecifications {

    private TaskSpecifications() {
    }

    /** Restricts every listing to one owner's tasks. Always combined with the user's filter, never optional. */
    public static Specification<Task> ownedBy(UUID ownerId) {
        if (ownerId == null) {
            throw new IllegalArgumentException("ownerId is required");
        }
        return (root, query, cb) -> cb.equal(root.get("ownerId"), ownerId);
    }

    public static Specification<Task> withFilter(TaskFilter filter) {
        return (root, query, cb) -> {
            List<Predicate> predicates = new ArrayList<>();

            if (filter.statuses() != null && !filter.statuses().isEmpty()) {
                predicates.add(root.get("status").in(filter.statuses()));
            }
            if (filter.priority() != null) {
                predicates.add(cb.equal(root.get("priority"), filter.priority()));
            }
            if (filter.dueDate() != null) {
                predicates.add(cb.equal(root.get("dueDate"), filter.dueDate()));
            }
            if (filter.dueDateFrom() != null) {
                predicates.add(cb.greaterThanOrEqualTo(root.get("dueDate"), filter.dueDateFrom()));
            }
            if (filter.dueDateTo() != null) {
                predicates.add(cb.lessThanOrEqualTo(root.get("dueDate"), filter.dueDateTo()));
            }
            // Every word of the search must appear in the title or the description, ignoring case, punctuation and
            // word order: "Review architecture document." and "\"review the Architecture Document\"" both find
            // "Review Architecture Document". An agent often passes the user's quoted words, with the quotes.
            for (String word : searchWords(filter.search())) {
                String pattern = "%" + escapeLike(word) + "%";
                predicates.add(cb.or(
                        cb.like(cb.lower(root.get("title")), pattern, '\\'),
                        cb.like(cb.lower(cb.coalesce(root.get("description"), "")), pattern, '\\')
                ));
            }

            return cb.and(predicates.toArray(Predicate[]::new));
        };
    }

    /** Words that describe the request, not the task ("my task called ..."): ignored when other words remain. */
    private static final java.util.Set<String> FILLER_WORDS = java.util.Set.of(
            "a", "an", "the", "my", "our", "your", "this", "that", "task", "tasks", "called", "titled", "named");

    /**
     * The words of a search, lower case, without punctuation or quotes, and without filler words when other words
     * remain; empty when there are none.
     */
    static List<String> searchWords(String search) {
        List<String> words = new ArrayList<>();
        if (search == null) {
            return words;
        }
        for (String word : search.toLowerCase(java.util.Locale.ROOT).split("[^\\p{L}\\p{N}]+")) {
            if (!word.isEmpty() && !words.contains(word)) {
                words.add(word);
            }
        }
        List<String> meaningful = words.stream().filter(word -> !FILLER_WORDS.contains(word)).toList();
        return meaningful.isEmpty() ? words : meaningful;
    }

    /** Words contain only letters and digits, so they never carry LIKE wildcards; escaped anyway, defensively. */
    private static String escapeLike(String word) {
        return word.replace("\\", "\\\\").replace("%", "\\%").replace("_", "\\_");
    }

    /**
     * Applies ORDER BY. Priority is stored as text (LOW/MEDIUM/HIGH), so a plain column sort
     * would be alphabetical; a CASE expression maps it to its logical rank instead.
     * Null due dates are always placed last so they never hide real deadlines.
     */
    public static Specification<Task> sortedBy(TaskSort sort) {
        return (root, query, cb) -> {
            if (query == null) {
                return null;
            }
            boolean asc = sort.direction() == TaskSort.Direction.ASC;
            List<Order> orders = new ArrayList<>();

            switch (sort.field()) {
                case DUE_DATE -> {
                    Path<Object> dueDate = root.get("dueDate");
                    orders.add(cb.asc(cb.selectCase().when(cb.isNull(dueDate), 1).otherwise(0)));
                    orders.add(direction(cb, dueDate, asc));
                }
                case PRIORITY -> orders.add(direction(cb, priorityRank(root, cb), asc));
                case UPDATED_AT -> orders.add(direction(cb, root.get("updatedAt"), asc));
                case CREATED_AT -> orders.add(direction(cb, root.get("createdAt"), asc));
            }

            // Stable tie-breaker so pagination never shuffles rows between pages.
            if (sort.field() != TaskSort.Field.CREATED_AT) {
                orders.add(cb.desc(root.get("createdAt")));
            }

            query.orderBy(orders);
            return null;
        };
    }

    private static Expression<Integer> priorityRank(Root<Task> root, CriteriaBuilder cb) {
        return cb.<Integer>selectCase()
                .when(cb.equal(root.get("priority"), TaskPriority.HIGH), 3)
                .when(cb.equal(root.get("priority"), TaskPriority.MEDIUM), 2)
                .otherwise(1);
    }

    private static Order direction(CriteriaBuilder cb, Expression<?> expression, boolean asc) {
        return asc ? cb.asc(expression) : cb.desc(expression);
    }
}
