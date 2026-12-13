package com.example.scan_dineCustomer.repo;

import com.example.scan_dineCustomer.entity.Restaurant;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.stereotype.Repository;

import java.util.List;
import java.util.Optional;

@Repository
public interface RestaurantRepository extends JpaRepository<Restaurant, String> {
    Optional<Restaurant> findBySlug(String slug);

    @Query(value =
            """
             SELECt r.*
                     FROM restaurant r JOIN customer c ON
                    c.restaurant_id = r.id
                    JOIN category rc ON rc.restaurant_id = r.id
                    GROUP BY r.id
                    HAVING COUNT(DISTINCT c.id)> 1000
                    AND  COUNT(DISTINCT rc.id) = 4"""
            , nativeQuery = true)
    List<Restaurant> findPopularResturant();
}
