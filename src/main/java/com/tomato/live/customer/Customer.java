package com.tomato.live.customer;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import java.util.UUID;

@Entity
@Table(name = "customers")
public class Customer {

    @Id
    @Column(name = "user_id")
    private UUID userId;

    private String name;
    private Double lat;
    private Double lng;

    protected Customer() {
    }

    public Customer(UUID userId, String name, Double lat, Double lng) {
        this.userId = userId;
        this.name = name;
        this.lat = lat;
        this.lng = lng;
    }
}
