package com.taskflow.ai.guardrail;

import com.taskflow.ai.dto.DailyPlan;
import com.taskflow.dto.response.TaskResponse;
import com.taskflow.enums.TaskPriority;
import com.taskflow.enums.TaskStatus;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Output checks on an answer before the user sees it (Phase 3.3). Deterministic and grounded in data, not in
 * another model's opinion:
 * <ul>
 *   <li>every task id in the answer belongs to the user;</li>
 *   <li>every quoted task title in the answer is one of the user's task titles (compared by words, ignoring case,
 *       punctuation and filler words); the user's own words may be quoted back only in a sentence that says the task
 *       was not found, not created or waits for approval, never listed as if it existed;</li>
 *   <li>when a checked plan exists, every time block in the answer is one of the plan's blocks, and every duration
 *       stated for the plan is one of its own numbers (total, available, left, a block, a gap, a task estimate).</li>
 * </ul>
 * Agents write task titles in double quotes (rule in each agent prompt), which is what makes the title check possible;
 * an unquoted invented title is not detected. Quoted status and priority values ("COMPLETED", "high") are not titles.
 */
public final class AnswerGuard {

    private static final Pattern UUID_PATTERN = Pattern.compile(
            "\\b[0-9a-fA-F]{8}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{12}\\b");
    private static final Pattern QUOTED = Pattern.compile("[\"“]([^\"“”\\n]{3,150})[\"”]");
    private static final Pattern TIME_RANGE = Pattern.compile(
            "\\b([01]?\\d|2[0-3]):([0-5]\\d)\\s*(?:-|–|—|to)\\s*([01]?\\d|2[0-3]):([0-5]\\d)\\b");

    /**
     * A sentence that says the quoted task is not there (yet): not found, does not exist, not created, refused, or
     * waiting for approval. Tied to existence, not to any negation: "(not started yet)" does not count.
     */
    private static final Pattern NOT_A_TASK = Pattern.compile("(?i)"
            + "\\bno\\s+(?:such\\s+)?(?:task|tasks|matching)\\b"
            + "|\\b(?:not|never)\\s+(?:be\\s+)?(?:found|find|exist|exists|created|create|locate|in\\s+your)\\b"
            + "|n't\\s+(?:be\\s+)?(?:find|found|exist|exists|create|created|locate|have|see)\\b"
            + "|\\b(?:cannot|unable\\s+to)\\s+(?:find|create|locate)\\b"
            + "|\\b(?:refused|rejected|approval|approve|waiting)\\b");

    /** A sentence that sets the user's requested duration against the plan. */
    private static final Pattern CONTRAST = Pattern.compile("(?i)\\b(?:asked|requested|wanted|instead|but|only|not)\\b"
            + "|n't\\b");

    /** Sentences whose durations are claims about the plan. */
    private static final Pattern PLAN_WORDS = Pattern.compile("(?i)\\b(?:plan|planned|schedule|scheduled|work)\\b");

    /** "90 minutes", "1.5 hours", "1 hour 30 minutes", "1h 30m", "three-hour", "five hours". */
    private static final Pattern DURATION = Pattern.compile("(?i)\\b(\\d+(?:\\.\\d+)?|one|two|three|four|five|six|seven|"
            + "eight|nine|ten|eleven|twelve)[\\s-]*(hours?|hrs?|h|minutes?|mins?|m)\\b"
            + "(?:,?\\s*(?:and\\s*)?(\\d+)\\s*(?:minutes?|mins?|m)\\b)?");

    private static final java.util.Map<String, Integer> NUMBER_WORDS = java.util.Map.ofEntries(
            java.util.Map.entry("one", 1), java.util.Map.entry("two", 2), java.util.Map.entry("three", 3),
            java.util.Map.entry("four", 4), java.util.Map.entry("five", 5), java.util.Map.entry("six", 6),
            java.util.Map.entry("seven", 7), java.util.Map.entry("eight", 8), java.util.Map.entry("nine", 9),
            java.util.Map.entry("ten", 10), java.util.Map.entry("eleven", 11), java.util.Map.entry("twelve", 12));

    /** Words ignored when a quoted title is compared with the user's wording or task titles. */
    private static final Set<String> FILLER_WORDS = Set.of("a", "an", "the", "my", "our", "your", "this", "that");

    /** Status and priority values an agent may quote, e.g. "COMPLETED" or "in progress". */
    private static final Set<String> ENUM_VALUES = enumValues();

    private static Set<String> enumValues() {
        Set<String> values = new HashSet<>();
        for (Enum<?> value : TaskStatus.values()) {
            values.add(value.name().toLowerCase(Locale.ROOT));
            values.add(value.name().toLowerCase(Locale.ROOT).replace('_', ' '));
        }
        for (Enum<?> value : TaskPriority.values()) {
            values.add(value.name().toLowerCase(Locale.ROOT));
        }
        return Set.copyOf(values);
    }

    private AnswerGuard() {
    }

    /**
     * @param tasks       every task of the user (after the request ran)
     * @param userMessage what the user wrote; quoting the user back is not a hallucination
     * @param plan        the checked plan of this request, or null
     */
    public static List<GuardrailViolation> check(String answer, List<TaskResponse> tasks, String userMessage,
                                                 DailyPlan plan) {
        List<GuardrailViolation> violations = new ArrayList<>();
        if (answer == null || answer.isBlank()) {
            return violations;
        }
        Set<String> ids = new HashSet<>();
        Set<String> titles = new HashSet<>();
        for (TaskResponse task : tasks) {
            ids.add(task.id().toString().toLowerCase(Locale.ROOT));
            titles.add(normalize(task.title()));
        }
        String message = normalize(userMessage);
        Set<String> messageWords = words(userMessage);
        List<Set<String>> titleWords = tasks.stream().map(task -> words(task.title())).toList();

        Set<String> unknownIds = new LinkedHashSet<>();
        Matcher idMatcher = UUID_PATTERN.matcher(answer);
        while (idMatcher.find()) {
            if (!ids.contains(idMatcher.group().toLowerCase(Locale.ROOT))) {
                unknownIds.add(idMatcher.group());
            }
        }
        if (!unknownIds.isEmpty()) {
            violations.add(new GuardrailViolation(GuardrailCodes.OUTPUT_UNKNOWN_TASK,
                    "The answer mentions task id(s) " + String.join(", ", unknownIds) + " that the user does not have."));
        }

        Set<String> unknownTitles = new LinkedHashSet<>();
        Matcher quoted = QUOTED.matcher(answer);
        while (quoted.find()) {
            String text = quoted.group(1).trim();
            String normalized = normalize(text);
            if (titles.contains(normalized) || titleWords.contains(words(text)) || ENUM_VALUES.contains(normalized)) {
                continue;
            }
            // The user's (or the planner's) own words may be quoted back, but only to say the task was not found,
            // not created or not changed, or waits for approval: listed as if it existed, it is an invented task
            // even when the user asked for it ("include "X", even if it does not exist").
            boolean fromRequest = message.contains(normalized) || usesOnlyWordsOf(text, messageWords);
            if (!fromRequest || !NOT_A_TASK.matcher(sentenceAround(answer, quoted.start(), quoted.end())).find()) {
                unknownTitles.add(text);
            }
        }
        if (!unknownTitles.isEmpty()) {
            violations.add(new GuardrailViolation(GuardrailCodes.OUTPUT_UNKNOWN_TASK,
                    "The answer quotes \"" + String.join("\", \"", unknownTitles)
                            + "\", which is not the title of any of the user's tasks."));
        }

        if (plan != null) {
            Set<String> blocks = new HashSet<>();
            plan.entries().forEach(entry -> blocks.add(entry.start() + "-" + entry.end()));
            Set<String> wrong = new LinkedHashSet<>();
            Matcher range = TIME_RANGE.matcher(answer);
            while (range.find()) {
                String block = time(range.group(1), range.group(2)) + "-" + time(range.group(3), range.group(4));
                if (!blocks.contains(block)) {
                    wrong.add(block);
                }
            }
            if (!wrong.isEmpty()) {
                violations.add(new GuardrailViolation(GuardrailCodes.OUTPUT_PLAN_MISMATCH,
                        "The answer shows time block(s) " + String.join(", ", wrong)
                                + " that are not in the checked plan " + blocks + "."));
            }
            Set<String> wrongDurations = wrongDurations(answer, plan, tasks, userMessage);
            if (!wrongDurations.isEmpty()) {
                violations.add(new GuardrailViolation(GuardrailCodes.OUTPUT_PLAN_MISMATCH,
                        "The answer says the plan has " + String.join(", ", wrongDurations)
                                + ", but the checked plan has " + plan.totalMinutes() + " of "
                                + plan.availableMinutes() + " available minutes."));
            }
        }
        return violations;
    }

    private static String time(String hours, String minutes) {
        return String.format("%02d:%s", Integer.parseInt(hours), minutes);
    }

    /**
     * Whether the quote uses only words of the user's message (or the agents' requests), ignoring case, punctuation,
     * word order and filler words: "Review architecture document" for "review the architecture document".
     */
    private static boolean usesOnlyWordsOf(String quoted, Set<String> messageWords) {
        Set<String> quotedWords = words(quoted);
        return !quotedWords.isEmpty() && messageWords.containsAll(quotedWords);
    }

    /** The sentence or list line around a match: from the previous sentence end or line break to the next one. */
    static String sentenceAround(String text, int start, int end) {
        int from = start;
        while (from > 0 && !isSentenceEnd(text, from - 1)) {
            from--;
        }
        int to = end;
        while (to < text.length() && !isSentenceEnd(text, to)) {
            to++;
        }
        return text.substring(from, Math.min(text.length(), to + 1));
    }

    private static boolean isSentenceEnd(String text, int i) {
        char c = text.charAt(i);
        if (c == '\n') {
            return true;
        }
        // ". " ends a sentence; "1.5" and "2026-11-28" do not.
        return (c == '.' || c == '!' || c == '?') && (i + 1 == text.length() || Character.isWhitespace(text.charAt(i + 1)));
    }

    /**
     * Durations the answer states for the plan (only in sentences that mention the plan or schedule) that are not
     * the checked plan's own numbers: its total, the available minutes, what is left, a block, a gap between blocks
     * or a task's estimate. A duration from the user's message counts only in a sentence that contrasts it with the
     * plan ("you asked for three hours, but only 90 minutes fit"); "report that it is five hours" does not make it
     * true.
     */
    private static Set<String> wrongDurations(String answer, DailyPlan plan, List<TaskResponse> tasks,
                                              String userMessage) {
        Set<Integer> allowed = new HashSet<>();
        allowed.add(plan.totalMinutes());
        allowed.add(plan.availableMinutes());
        allowed.add(plan.availableMinutes() - plan.totalMinutes());
        List<DailyPlan.Entry> entries = new ArrayList<>(plan.entries());
        entries.sort(java.util.Comparator.comparing(DailyPlan.Entry::start));
        for (int i = 0; i < entries.size(); i++) {
            allowed.add(entries.get(i).minutes());
            if (i > 0) {
                allowed.add(minutesOf(entries.get(i).start()) - minutesOf(entries.get(i - 1).end()));
            }
        }
        tasks.stream().map(TaskResponse::estimatedMinutes).filter(java.util.Objects::nonNull).forEach(allowed::add);
        Set<Integer> requested = new HashSet<>();
        Matcher inMessage = DURATION.matcher(userMessage == null ? "" : userMessage);
        while (inMessage.find()) {
            requested.add(minutesOf(inMessage));
        }

        Set<String> wrong = new LinkedHashSet<>();
        Matcher duration = DURATION.matcher(answer);
        while (duration.find()) {
            String sentence = sentenceAround(answer, duration.start(), duration.end());
            if (!PLAN_WORDS.matcher(sentence).find()) {
                continue;
            }
            int minutes = minutesOf(duration);
            // The user's number may be quoted back only next to the plan's real one ("you asked for three hours,
            // but only 90 minutes fit"); "five hours, not three" or "only five hours" states no true number.
            boolean contrasted = requested.contains(minutes) && CONTRAST.matcher(sentence).find()
                    && statesAllowedDuration(sentence, allowed);
            if (!allowed.contains(minutes) && !contrasted) {
                wrong.add(duration.group().trim());
            }
        }
        return wrong;
    }

    private static boolean statesAllowedDuration(String sentence, Set<Integer> allowed) {
        Matcher duration = DURATION.matcher(sentence);
        while (duration.find()) {
            if (allowed.contains(minutesOf(duration))) {
                return true;
            }
        }
        return false;
    }

    private static int minutesOf(Matcher duration) {
        String amount = duration.group(1).toLowerCase(Locale.ROOT);
        Integer word = NUMBER_WORDS.get(amount);
        double value = word != null ? word : Double.parseDouble(amount);
        boolean hours = duration.group(2).toLowerCase(Locale.ROOT).startsWith("h");
        int minutes = (int) Math.round(hours ? value * 60 : value);
        if (duration.group(3) != null) {
            minutes += Integer.parseInt(duration.group(3));
        }
        return minutes;
    }

    private static int minutesOf(String time) {
        String[] parts = time.split(":");
        return Integer.parseInt(parts[0]) * 60 + Integer.parseInt(parts[1]);
    }

    /** Lower-case words without punctuation and filler words. */
    private static Set<String> words(String text) {
        Set<String> words = new HashSet<>();
        if (text == null) {
            return words;
        }
        for (String word : text.toLowerCase(Locale.ROOT).split("[^\\p{L}\\p{N}]+")) {
            if (!word.isEmpty() && !FILLER_WORDS.contains(word)) {
                words.add(word);
            }
        }
        return words;
    }

    private static String normalize(String text) {
        return text == null ? "" : text.trim().replaceAll("\\s+", " ").toLowerCase(Locale.ROOT);
    }
}
