package com.example.scan_dineCustomer.repo;

import com.example.scan_dineCustomer.entity.MenuItem;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.stereotype.Repository;

import java.util.List;

@Repository
public interface MenuItemRepository extends JpaRepository<MenuItem, String> {
    List<MenuItem> findByCategory_Id(String categoryId);
    boolean existsByNameAndRestaurant_Id(String name, String restaurantId);

    @Query("""
            select item from MenuItem item
            join fetch item.category category
            where item.restaurant.id = :restaurantId
              and item.active = true and item.available = true
              and category.active = true and category.available = true
            order by category.displayOrder, item.displayOrder, item.name
            """)
    List<MenuItem> findAvailableMenu(@Param("restaurantId") String restaurantId);
}
