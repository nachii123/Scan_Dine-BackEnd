package com.jarvis.aiagent;

import com.example.scan_dineCustomer.entity.MenuItem;
import com.example.scan_dineCustomer.repo.MenuItemRepository;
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
    private final MenuItemRepository menuItemRepository;

    public RestaurantChatContext(@Qualifier("restaurantDataSource") DataSource restaurantDataSource,
                                 @Qualifier("tableDataSource") DataSource tableDataSource,
                                 MenuItemRepository menuItemRepository) {
        this.restaurantDb = new JdbcTemplate(restaurantDataSource);
        this.tableDb = new JdbcTemplate(tableDataSource);
        this.menuItemRepository = menuItemRepository;
    }

    public void requireActive(String restaurantId) {
        Integer count = restaurantDb.queryForObject(
                "select count(*) from restaurants.restaurant where id = ? and active = true",
                Integer.class, restaurantId);
        if (count == null || count == 0) {
            throw new IllegalArgumentException("Restaurant not found or inactive");
        }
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

        List<MenuItem> menuItems = menuItemRepository.findAvailableMenu(restaurantId);
        for (MenuItem item : menuItems) {
            context.append("- ").append(item.getName())
                    .append(" [itemId=").append(item.getId())
                    .append(", category=").append(item.getCategory().getName())
                    .append(", price=").append(item.getBasePrice())
                    .append(", foodType=").append(item.getFoodType())
                    .append(", spiceLevel=").append(item.getSpiceLevel())
                    .append(", featured=").append(item.isFeatured())
                    .append(", orderedQuantity=")
                    .append(orderCounts.getOrDefault(item.getId(), 0))
                    .append("]");
            String description = item.getDescription();
            if (description != null && !description.isBlank()) {
                context.append(" Description: ").append(description.replaceAll("[\\r\\n]+", " "));
            }
            context.append('\n');
        }
        if (menuItems.isEmpty()) {
            context.append("No available menu items.\n");
        }
        return context.toString();
    }
}
