package com.intelcops.txnagent.playbook;

import com.intelcops.txnagent.config.AppProperties;
import com.intelcops.txnagent.playbook.Playbook.Selection;
import jakarta.validation.ConstraintViolation;
import jakarta.validation.Validator;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;
import org.yaml.snakeyaml.Yaml;
import tools.jackson.databind.json.JsonMapper;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.*;
import java.util.stream.Collectors;
import java.util.stream.Stream;

/** Loads and validates playbooks once at startup. Invalid playbooks stop the application: fail closed. */
@Component
public class PlaybookRegistry {
    private static final Logger log = LoggerFactory.getLogger(PlaybookRegistry.class);
    public static final Set<String> SPECIALISTS = Set.of("transaction-research", "lifecycle-analysis",
            "transaction-correlation", "exception-analysis", "evidence-review");

    private final Map<String, Playbook> playbooks = new LinkedHashMap<>();

    @org.springframework.beans.factory.annotation.Autowired
    public PlaybookRegistry(AppProperties props, JsonMapper mapper, Validator validator) throws IOException {
        this(Path.of(props.paths().playbooks()), mapper, validator);
    }

    public PlaybookRegistry(Path dir, JsonMapper mapper, Validator validator) throws IOException {
        try (Stream<Path> files = Files.list(dir)) {
            for (Path file : files.filter(f -> f.toString().endsWith(".yaml")).sorted().toList()) {
                Playbook p = mapper.convertValue(new Yaml().load(Files.readString(file)), Playbook.class);
                Set<ConstraintViolation<Playbook>> violations = validator.validate(p);
                List<String> problems = violations.stream().map(v -> v.getPropertyPath() + " " + v.getMessage()).collect(Collectors.toList());
                if (p.specialists() != null) p.specialists().stream().filter(s -> !SPECIALISTS.contains(s)).forEach(s -> problems.add("unknown specialist " + s));
                if (playbooks.containsKey(p.id())) problems.add("duplicate id " + p.id());
                if (!problems.isEmpty()) throw new IllegalStateException("Invalid playbook " + file.getFileName() + ": " + problems);
                playbooks.put(p.id(), p);
            }
        }
        if (playbooks.isEmpty()) throw new IllegalStateException("No playbooks found in " + dir.toAbsolutePath());
        log.info("Loaded {} playbooks from {}: {}", playbooks.size(), dir, playbooks.keySet());
    }

    public Collection<Playbook> all() { return playbooks.values(); }

    public Optional<Playbook> get(String id) { return Optional.ofNullable(playbooks.get(id)); }

    /**
     * Deterministic selection: an exception trigger wins, then the playbook with the most intent phrases in the
     * question, then a default. ponytail: keyword scoring, not an LLM classifier; swap in a model-backed
     * classifier here if intents become ambiguous. Either way only enabled, approved playbooks can be returned.
     */
    public Selection select(String question, List<String> transactionRefs, String trigger) {
        List<Playbook> enabled = playbooks.values().stream().filter(Playbook::enabled).toList();
        if (trigger != null)
            for (Playbook p : enabled)
                if (p.triggers() != null && p.triggers().contains(trigger))
                    return new Selection(p, "Triggered by lifecycle exception " + trigger);
        String q = question == null ? "" : question.toLowerCase();
        Playbook best = null;
        List<String> bestHits = List.of();
        for (Playbook p : enabled) {
            List<String> hits = p.intents().stream().filter(i -> q.contains(i.toLowerCase())).toList();
            if (hits.size() > bestHits.size()) { best = p; bestHits = hits; }
        }
        if (best != null) return new Selection(best, "Matched intent phrases " + bestHits);
        String fallback = transactionRefs == null || transactionRefs.isEmpty() ? "anomaly-investigation" : "transaction-investigation";
        Playbook p = Optional.ofNullable(playbooks.get(fallback)).filter(Playbook::enabled).orElse(enabled.getFirst());
        return new Selection(p, "No intent phrase matched; default for a request "
                + (transactionRefs == null || transactionRefs.isEmpty() ? "without" : "with") + " transaction references");
    }
}
