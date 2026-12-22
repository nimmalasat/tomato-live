package com.tomato.live.restaurant;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import java.util.UUID;

@Entity
@Table(name = "restaurants")
public class Restaurant {

    @Id
    @Column(name = "user_id")
    private UUID userId;

    private String name;
    private double lat;
    private double lng;

    @Column(name = "prep_minutes")
    private int prepMinutes;

    protected Restaurant() {
    }

    public Restaurant(UUID userId, String name, double lat, double lng, int prepMinutes) {
        this.userId = userId;
        this.name = name;
        this.lat = lat;
        this.lng = lng;
        this.prepMinutes = prepMinutes;
    }
}
