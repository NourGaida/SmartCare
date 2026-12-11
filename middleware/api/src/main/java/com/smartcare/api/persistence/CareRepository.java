package com.smartcare.api.persistence;

import com.smartcare.core.persistence.MongoProvider;

import com.mongodb.client.MongoCollection;
import com.mongodb.client.MongoDatabase;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.inject.Inject;
import org.bson.Document;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.Date;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.HashSet;

import static com.mongodb.client.model.Filters.*;
import static com.mongodb.client.model.Projections.excludeId;
import static com.mongodb.client.model.Projections.include;
import static com.mongodb.client.model.Projections.fields;
import static com.mongodb.client.model.Sorts.ascending;

/**
 * Assignments, devices and patient names. Names and roles come from the read-only
 * {@code user_directory} view (userId, displayName, role, active): the API's MongoDB account
 * cannot read {@code users}, so password hashes and e-mail addresses stay out of this JVM.
 */
@ApplicationScoped
public class CareRepository {
    private final MongoCollection<Document> assignments;
    private final MongoCollection<Document> users;
    private final MongoCollection<Document> devices;
    private final MongoCollection<Document> ownership;

    protected CareRepository() { this(null, null, null, null); }

    @Inject
    public CareRepository(MongoProvider provider) { this(provider.database()); }

    public CareRepository(MongoDatabase database) {
        this(database.getCollection(SchemaInitializer.ASSIGNMENTS), database.getCollection(SchemaInitializer.USER_DIRECTORY),
                database.getCollection(SchemaInitializer.DEVICES), database.getCollection(SchemaInitializer.DEVICE_OWNERSHIP));
    }

    private CareRepository(MongoCollection<Document> assignments, MongoCollection<Document> users,
                           MongoCollection<Document> devices, MongoCollection<Document> ownership) {
        this.assignments = assignments;
        this.users = users;
        this.devices = devices;
        this.ownership = ownership;
    }

    public boolean isAssigned(String professionalId, String patientId) {
        return assignments.find(and(eq("professionalId", professionalId), eq("patientId", patientId)))
                .projection(include("_id")).first() != null;
    }

    /** Current membership, never a payload-supplied patient or a cached session role. */
    public Set<String> pushRecipients(String patientId) {
        if (patientId == null || findPatient(patientId).isEmpty()) return Set.of();
        Set<String> recipients = new HashSet<>();
        recipients.add(patientId);
        List<String> professionals = assignments.find(eq("patientId", patientId))
                .map(row -> row.getString("professionalId")).into(new ArrayList<>());
        if (!professionals.isEmpty()) {
            users.find(and(in("userId", professionals), eq("role", "PROFESSIONAL"), eq("active", true)))
                    .projection(fields(excludeId(), include("userId")))
                    .forEach(row -> recipients.add(row.getString("userId")));
        }
        return Set.copyOf(recipients);
    }

    public Optional<Patient> findPatient(String patientId) {
        Document row = users.find(and(eq("userId", patientId), eq("role", "PATIENT"), eq("active", true)))
                .projection(fields(excludeId(), include("userId", "displayName"))).first();
        return Optional.ofNullable(row).map(CareRepository::patient);
    }

    public List<Patient> assignedPatients(String professionalId) {
        List<String> ids = assignments.find(eq("professionalId", professionalId))
                .map(row -> row.getString("patientId")).into(new ArrayList<>());
        if (ids.isEmpty()) return List.of();
        List<Patient> patients = users.find(and(in("userId", ids), eq("role", "PATIENT"), eq("active", true)))
                .projection(fields(excludeId(), include("userId", "displayName")))
                .map(CareRepository::patient).into(new ArrayList<>());
        patients.sort(Comparator.comparing(Patient::name, String.CASE_INSENSITIVE_ORDER).thenComparing(Patient::id));
        return patients;
    }

    public List<Device> activeDevices(String patientId) {
        Date now = new Date();
        List<String> ids = ownership.find(and(eq("patientId", patientId), lte("validFrom", now),
                        or(eq("validTo", null), gt("validTo", now))))
                .map(row -> row.getString("deviceId")).into(new ArrayList<>());
        if (ids.isEmpty()) return List.of();
        return devices.find(and(in("deviceId", ids), eq("status", "ENROLLED")))
                .sort(ascending("deviceId"))
                .map(row -> new Device(row.getString("deviceId"), Boolean.TRUE.equals(row.getBoolean("simulationEnabled"))))
                .into(new ArrayList<>());
    }

    private static Patient patient(Document row) {
        String id = row.getString("userId");
        return new Patient(id, row.getString("displayName") == null ? id : row.getString("displayName"));
    }

    public record Patient(String id, String name) {}
    public record Device(String id, boolean simulationEnabled) {}
}
