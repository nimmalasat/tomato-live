package com.tomato.live.rider;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import java.util.UUID;

/** active_orders and pending_offers are left to database defaults; dispatch updates them with SQL. */
@Entity
@Table(name = "riders")
public class Rider {

    @Id
    @Column(name = "user_id")
    private UUID userId;

    private String name;
    private int capacity;

    protected Rider() {
    }

    public Rider(UUID userId, String name, int capacity) {
        this.userId = userId;
        this.name = name;
        this.capacity = capacity;
    }
}
