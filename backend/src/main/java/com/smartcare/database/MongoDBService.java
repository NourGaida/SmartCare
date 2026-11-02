package com.smartcare.database;

import com.mongodb.client.MongoClient;
import com.mongodb.client.MongoClients;
import com.mongodb.client.MongoCollection;
import com.mongodb.client.MongoDatabase;
import jakarta.annotation.PostConstruct;
import jakarta.annotation.PreDestroy;
import jakarta.enterprise.context.ApplicationScoped;
import org.bson.Document;

@ApplicationScoped
public class MongoDBService {

    private static final String DEFAULT_URI = "mongodb://localhost:27017";
    private static final String DEFAULT_DATABASE = "smartcare";

    private MongoClient mongoClient;
    private MongoDatabase database;
    private String databaseName;

    @PostConstruct
    void initialize() {
        String uri = environmentOrDefault("MONGODB_URI", DEFAULT_URI);
        databaseName = environmentOrDefault("MONGODB_DATABASE", DEFAULT_DATABASE);
        mongoClient = MongoClients.create(uri);
        database = mongoClient.getDatabase(databaseName);
    }

    public MongoDatabase getDatabase() {
        return database;
    }

    public String getDatabaseName() {
        return databaseName;
    }

    public MongoCollection<Document> getCollection(String collectionName) {
        return database.getCollection(collectionName);
    }

    public void ping() {
        database.runCommand(new Document("ping", 1));
    }

    @PreDestroy
    void close() {
        if (mongoClient != null) {
            mongoClient.close();
        }
    }

    private static String environmentOrDefault(String name, String defaultValue) {
        String value = System.getenv(name);
        return value == null || value.isBlank() ? defaultValue : value;
    }
}
