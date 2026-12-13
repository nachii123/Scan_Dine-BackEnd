package com.jarvis.aiagent;

import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;

import javax.sql.DataSource;
import java.util.List;
import java.util.Map;

/** Reads only the selected restaurant's public catalog and aggregate order counts. */
@Service
public class RestaurantChatContext {
    private final JdbcTemplate restaurantDb;
    private final JdbcTemplate tableDb;

    public RestaurantChatContext(@Qualifier("restaurantDataSource") DataSource restaurantDataSource,
                                 @Qualifier("tableDataSource") DataSource tableDataSource) {
        this.restaurantDb = new JdbcTemplate(restaurantDataSource);
        this.tableDb = new JdbcTemplate(tableDataSource);
    }

    public String load(String restaurantId) {
        List<String> restaurants = restaurantDb.query(
                "select name, city, address, phone, currency from restaurants.restaurant where id = ? and active = true",
                (rs, row) -> "Restaurant: " + rs.getString("name") + " (ID: " + restaurantId + ")\n"
                        + "City: " + rs.getString("city") + "\n"
                        + "Address: " + rs.getString("address") + "\n"
                        + "Phone: " + rs.getString("phone") + "\n"
                        + "Currency: " + rs.getString("currency") + "\n", restaurantId);
        if (restaurants.isEmpty()) {
            throw new IllegalArgumentException("Restaurant not found or inactive");
        }

        Map<String, Integer> orderCounts = tableDb.query("""
                select oi.menu_item_id, cast(sum(oi.quantity) as integer) as ordered_quantity
                from tables.order_item oi
                join tables.dine_order o on o.id = oi.order_id
                where o.restaurant_id = ?
                  and o.status <> 'CANCELLED'
                  and oi.status in ('ACCEPTED', 'PREPARING', 'READY', 'SERVED')
                group by oi.menu_item_id
                """, rs -> {
            Map<String, Integer> counts = new java.util.HashMap<>();
            while (rs.next()) counts.put(rs.getString(1), rs.getInt(2));
            return counts;
        }, restaurantId);

        StringBuilder context = new StringBuilder(restaurants.get(0))
                .append("Ordered quantity counts accepted, preparing, ready and served items; pending, rejected and cancelled items are excluded.\n")
                .append("Current available menu:\n");

        restaurantDb.query("""
                select m.id, m.name, m.description, m.base_price, m.food_type,
                       m.spice_level, c.name as category, m.featured
                from restaurants.menu_items m
                join restaurants.categories c on c.id = m.category_id
                where m.restaurant_id = ? and m.active = true and m.available = true
                  and c.active = true and c.available = true
                order by c.display_order, m.display_order, m.name
                """, rs -> {
            int count = 0;
            while (rs.next()) {
                count++;
                context.append("- ").append(rs.getString("name"))
                        .append(" [itemId=").append(rs.getString("id"))
                        .append(", category=").append(rs.getString("category"))
                        .append(", price=").append(rs.getBigDecimal("base_price"))
                        .append(", foodType=").append(rs.getString("food_type"))
                        .append(", spiceLevel=").append(rs.getString("spice_level"))
                        .append(", featured=").append(rs.getBoolean("featured"))
                        .append(", orderedQuantity=")
                        .append(orderCounts.getOrDefault(rs.getString("id"), 0))
                        .append("]");
                String description = rs.getString("description");
                if (description != null && !description.isBlank()) {
                    context.append(" Description: ").append(description.replaceAll("[\\r\\n]+", " "));
                }
                context.append('\n');
            }
            if (count == 0) context.append("No available menu items.\n");
            return null;
        }, restaurantId);
        return context.toString();
    }
}
