package com.oscar.incident_manager;

import jakarta.validation.Valid;
import jakarta.validation.constraints.NotNull;
import java.time.Instant;
import java.util.List;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.server.ResponseStatusException;

@RestController
@RequestMapping("/api/incidents")
public class IncidentController {

    private static final Logger log = LoggerFactory.getLogger(IncidentController.class);

    public record StatusUpdate(@NotNull Incident.Status status) {}

    private final IncidentRepository repository;

    public IncidentController(IncidentRepository repository) {
        this.repository = repository;
    }

    @GetMapping
    public List<Incident> list(@RequestParam(required = false) Incident.Status status) {
        return status == null ? repository.findAll() : repository.findByStatus(status);
    }

    @GetMapping("/{id}")
    public Incident get(@PathVariable Long id) {
        return find(id);
    }

    @PostMapping
    @ResponseStatus(HttpStatus.CREATED)
    public Incident create(@Valid @RequestBody Incident incident) {
        Incident saved = repository.save(incident);
        log.info("Incident created id={} severity={}", saved.getId(), saved.getSeverity());
        return saved;
    }

    @PatchMapping("/{id}/status")
    public Incident updateStatus(@PathVariable Long id, @Valid @RequestBody StatusUpdate update) {
        Incident incident = find(id);
        incident.setStatus(update.status());
        incident.setResolvedAt(update.status() == Incident.Status.RESOLVED ? Instant.now() : null);
        log.info("Incident status changed id={} status={}", id, update.status());
        return repository.save(incident);
    }

    private Incident find(Long id) {
        return repository.findById(id).orElseThrow(
            () -> new ResponseStatusException(HttpStatus.NOT_FOUND, "Incident not found"));
    }
}