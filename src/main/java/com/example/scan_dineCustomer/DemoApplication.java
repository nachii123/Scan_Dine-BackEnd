package com.example.scan_dineCustomer;

import java.io.BufferedReader;
import java.io.InputStreamReader;
import java.net.HttpURLConnection;
import java.net.URI;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.boot.context.properties.ConfigurationPropertiesScan;
import org.springframework.boot.hibernate.autoconfigure.HibernateJpaAutoConfiguration;
import org.springframework.boot.jdbc.autoconfigure.DataSourceAutoConfiguration;
import org.springframework.context.annotation.ComponentScan;
//
//@SpringBootApplication(exclude = {
//        DataSourceAutoConfiguration.class,
//        HibernateJpaAutoConfiguration.class
//})
//// Scan both the original package and the new com.jarvis.aiagent package
//@ComponentScan(basePackages = {
//        "com.example.scan_dineCustomer",
//        "com.jarvis.aiagent"
//})
//@ConfigurationPropertiesScan(basePackages = {"com.example.scan_dineCustomer", "com.jarvis.aiagent"})
//public class DemoApplication {
//
//	public static void main(String[] args) {
//		SpringApplication.run(DemoApplication.class, args);
//	}
//
//}

@SpringBootApplication(exclude = {
        DataSourceAutoConfiguration.class,
        HibernateJpaAutoConfiguration.class
})
@ComponentScan(basePackages = {
        "com.example.scan_dineCustomer",
        "com.jarvis.aiagent"
})
@ConfigurationPropertiesScan(basePackages = {"com.example.scan_dineCustomer", "com.jarvis.aiagent"
})
public class DemoApplication {

    public static void main(String[] args) {
        SpringApplication.run(DemoApplication.class, args);
    }

    public static void printGrid(String urlString) {

        try {
            // Create URL
            URL url = URI.create(urlString).toURL();

            // Open HTTP connection
            HttpURLConnection connection =
                    (HttpURLConnection) url.openConnection();

            connection.setRequestMethod("GET");
            connection.setConnectTimeout(15000);
            connection.setReadTimeout(15000);

            // Send request
            int responseCode = connection.getResponseCode();

            if (responseCode != HttpURLConnection.HTTP_OK) {
                throw new RuntimeException(
                        "HTTP request failed: " + responseCode
                );
            }

            // Read HTML
            StringBuilder html = new StringBuilder();

            try (BufferedReader reader = new BufferedReader(
                    new InputStreamReader(
                            connection.getInputStream(),
                            StandardCharsets.UTF_8
                    )
            )) {
                String line;

                while ((line = reader.readLine()) != null) {
                    html.append(line);
                }
            }

            // Find table rows
            Pattern rowPattern = Pattern.compile(
                    "<tr[^>]*>(.*?)</tr>",
                    Pattern.CASE_INSENSITIVE | Pattern.DOTALL
            );

            Matcher rowMatcher =
                    rowPattern.matcher(html.toString());

            List<String> characters = new ArrayList<>();
            List<Integer> xCoordinates = new ArrayList<>();
            List<Integer> yCoordinates = new ArrayList<>();

            int maxX = 0;
            int maxY = 0;

            while (rowMatcher.find()) {

                String row = rowMatcher.group(1);

                // Find table cells
                Pattern cellPattern = Pattern.compile(
                        "<t[dh][^>]*>(.*?)</t[dh]>",
                        Pattern.CASE_INSENSITIVE | Pattern.DOTALL
                );

                Matcher cellMatcher = cellPattern.matcher(row);

                List<String> cells = new ArrayList<>();

                while (cellMatcher.find()) {

                    String cell = cellMatcher.group(1)
                            .replaceAll("<[^>]*>", "")
                            .replace("&nbsp;", " ")
                            .replace("&amp;", "&")
                            .replace("&lt;", "<")
                            .replace("&gt;", ">")
                            .trim();

                    cells.add(cell);
                }

                // Skip header or invalid rows
                if (cells.size() < 3) {
                    continue;
                }

                try {
                    String character = cells.get(0);
                    int x = Integer.parseInt(cells.get(1));
                    int y = Integer.parseInt(cells.get(2));

                    characters.add(character);
                    xCoordinates.add(x);
                    yCoordinates.add(y);

                    maxX = Math.max(maxX, x);
                    maxY = Math.max(maxY, y);

                } catch (NumberFormatException ignored) {
                    // Header row
                }
            }

            // Create grid
            char[][] grid = new char[maxY + 1][maxX + 1];

            // Fill empty positions with spaces
            for (char[] row : grid) {
                Arrays.fill(row, ' ');
            }

            // Place characters
            for (int i = 0; i < characters.size(); i++) {

                String character = characters.get(i);

                if (!character.isEmpty()) {
                    grid[yCoordinates.get(i)]
                            [xCoordinates.get(i)] = character.charAt(0);
                }
            }

            // Print grid
            for (char[] row : grid) {
                System.out.println(new String(row));
            }

        } catch (Exception e) {
            System.out.println("Error: " + e.getMessage());
        }
    }
}
