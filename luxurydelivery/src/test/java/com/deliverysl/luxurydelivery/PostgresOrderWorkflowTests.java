package com.deliverysl.luxurydelivery;

import com.deliverysl.luxurydelivery.user.model.AccessPermission;
import com.deliverysl.luxurydelivery.user.model.AccessRole;
import com.deliverysl.luxurydelivery.user.service.AccessScopeService;
import com.deliverysl.luxurydelivery.utils.DefaultsIds;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestInstance;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.builder.SpringApplicationBuilder;
import org.springframework.core.env.Environment;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.SqlParameterValue;
import org.springframework.jdbc.core.simple.SimpleJdbcInsert;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.TestPropertySource;
import org.springframework.transaction.support.TransactionTemplate;
import org.testcontainers.postgresql.PostgreSQLContainer;
import org.testcontainers.utility.DockerImageName;

import java.math.BigDecimal;
import java.sql.Types;
import java.time.LocalDateTime;
import java.time.LocalTime;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

@EnabledIfSystemProperty(named = "postgres.tests", matches = "true")
@ActiveProfiles(value = {"postgres", "demo"}, inheritProfiles = false)
@TestPropertySource(properties = "app.orders.simulated-payment=true")
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
@DirtiesContext
class PostgresOrderWorkflowTests extends OrderWorkflowTests {

    private static final String TEST_JWT_SECRET = "local-test-signing-key-not-for-runtime";
    private static final long DEFAULT_ID = DefaultsIds.DEFAULT_RESTAURANT_ID;
    private static final UUID CART_REVISION = UUID.fromString("9011c18b-1e0a-5d1a-8be3-8aed9e4b7f54");
    private static final List<String> FIXTURE_TABLES = List.of(
            "type", "restaurant", "category", "allergen", "product", "food", "drink", "product_allergen",
            "usuario", "user_roles", "admin", "client", "employee", "rider",
            "global_role_grant", "restaurant_membership", "customer_cart",
            "customer_cart_item", "orders", "orderline", "orderline_allergen_snapshot", "order_event");
    private static final List<String> IDENTITY_TABLES = List.of(
            "type", "restaurant", "category", "allergen", "product", "usuario", "orders", "orderline", "order_event");

    private static PostgreSQLContainer postgres;

    @Autowired
    private JdbcTemplate jdbc;

    @Autowired
    private TransactionTemplate transaction;

    @Autowired
    private Environment environment;

    @Autowired
    private AccessScopeService access;

    @DynamicPropertySource
    static void postgresDatasource(DynamicPropertyRegistry registry) {
        String externalUrl = System.getenv("BASE02_TEST_DB_URL");
        if (externalUrl != null && !externalUrl.isBlank()) {
            registry.add("DB_URL", () -> externalUrl);
            registry.add("DB_USER", () -> System.getenv("BASE02_TEST_DB_USER"));
            registry.add("DB_PASSWORD", () -> System.getenv("BASE02_TEST_DB_PASSWORD"));
            return;
        }

        DockerImageName image = DockerImageName.parse("postgis/postgis:18-3.6")
                .asCompatibleSubstituteFor("postgres");
        postgres = new PostgreSQLContainer(image);
        postgres.start();
        registry.add("DB_URL", postgres::getJdbcUrl);
        registry.add("DB_USER", postgres::getUsername);
        registry.add("DB_PASSWORD", postgres::getPassword);
    }

    @AfterAll
    static void stopContainer() {
        if (postgres != null) {
            postgres.stop();
        }
    }

    @BeforeAll
    void migrateFixtureFromH2() {
        assertThat(jdbc.queryForObject("SELECT current_schema()", String.class)).isEqualTo("delivery");
        assertThat(jdbc.queryForObject("""
                SELECT ST_SRID(ST_SetSRID(ST_MakePoint(0, 0), 4326))
                """, Integer.class)).isEqualTo(4326);
        assertThat(jdbc.queryForList("""
                SELECT version FROM flyway_schema_history WHERE success AND version IS NOT NULL
                """, String.class)).contains("1", "10");
        assertThat(jdbc.queryForList("SELECT id FROM type", Long.class)).containsExactly(DefaultsIds.DEFAULT_TYPE_ID);
        assertThat(jdbc.queryForList("SELECT id FROM restaurant", Long.class)).containsExactly(DEFAULT_ID);
        for (String table : FIXTURE_TABLES.subList(2, FIXTURE_TABLES.size())) {
            assertThat(jdbc.queryForObject("SELECT count(*) FROM " + table, Long.class))
                    .as("Fresh PostgreSQL table %s", table).isZero();
        }
        for (String table : List.of("refresh_token", "access_invitation", "access_audit")) {
            assertThat(jdbc.queryForObject("SELECT count(*) FROM " + table, Long.class)).isZero();
        }

        try (var legacy = new SpringApplicationBuilder(LuxurydeliveryApplication.class)
                .profiles("demo")
                .run("--spring.datasource.url=jdbc:h2:mem:base02_fixture", "--server.port=0",
                        "--spring.jpa.show-sql=false", "--jwt.secret=" + TEST_JWT_SECRET)) {
            var source = legacy.getBean(JdbcTemplate.class);
            source.update("INSERT INTO customer_cart (client_id, restaurant_id, revision) VALUES (6, 1, ?)",
                    CART_REVISION);
            source.update("INSERT INTO customer_cart_item (client_id, product_id, quantity) VALUES (6, 2, 2)");

            transaction.executeWithoutResult(status -> {
                for (String table : FIXTURE_TABLES) {
                    copyFixtureTable(source, table);
                }
                for (String table : IDENTITY_TABLES) {
                    jdbc.queryForObject("""
                            SELECT setval(pg_get_serial_sequence(?, 'id'), COALESCE(max(id), 1), max(id) IS NOT NULL)
                            FROM %s WHERE id <> ?
                            """.formatted(table), Long.class, "delivery." + table, DEFAULT_ID);
                }
            });
        }
    }

    @Test
    void preservesMigratedFixtureOnAnotherStartup() {
        try (var restarted = new SpringApplicationBuilder(LuxurydeliveryApplication.class)
                .profiles("postgres")
                .run("--server.address=127.0.0.1", "--server.port=0", "--jwt.secret=" + TEST_JWT_SECRET,
                        "--spring.datasource.url=" + environment.getRequiredProperty("DB_URL"),
                        "--spring.datasource.username=" + environment.getRequiredProperty("DB_USER"),
                        "--spring.datasource.password=" + environment.getRequiredProperty("DB_PASSWORD"))) {
            JdbcTemplate restored = restarted.getBean(JdbcTemplate.class);
            assertThat(restored.queryForMap("SELECT username, name FROM usuario WHERE id = 101"))
                    .containsEntry("username", "demo.catalogo").containsEntry("name", "Elena");
            assertThat(restored.queryForList("""
                    SELECT role FROM global_role_grant WHERE user_id = 102
                    """, String.class)).containsExactly("PLATFORM_ADMIN");
            assertThat(restored.queryForMap("""
                    SELECT restaurant_id, role FROM restaurant_membership WHERE user_id = 103
                    """)).containsEntry("restaurant_id", 101L).containsEntry("role", "KITCHEN");
            assertThat(restored.queryForMap("""
                    SELECT revision, product_id, quantity FROM customer_cart
                    JOIN customer_cart_item USING (client_id) WHERE client_id = 6
                    """)).containsEntry("revision", CART_REVISION).containsEntry("product_id", 2L)
                    .containsEntry("quantity", 2);
            assertThat(restored.queryForMap("SELECT client_id, total, currency FROM orders WHERE id = 205"))
                    .containsEntry("client_id", 101L).containsEntry("total", new BigDecimal("33.50"))
                    .containsEntry("currency", "EUR");
            assertThat(restored.queryForList("SELECT action FROM order_event WHERE order_id = 205 ORDER BY id",
                    String.class)).containsExactly("CREATED", "ACCEPT", "ASSIGN", "ACKNOWLEDGE_ASSIGNMENT",
                    "MARK_READY", "PICK_UP", "DELIVER");
            assertThat(restored.queryForObject("SELECT count(*) FROM flyway_schema_history WHERE version = '1'",
                    Long.class)).isEqualTo(1L);
            assertThat(restarted.getEnvironment().getProperty("app.orders.simulated-payment", Boolean.class, false))
                    .isFalse();
        }
    }

    @Test
    void acceptsAnInvitationAndRevokesTheGrantInSeparateTransactions() {
        long platformAdmin = 102L;
        long recipient = 107L;
        long restaurant = 102L;
        var invitation = access.issueInvitation(platformAdmin, recipient, restaurant, AccessRole.SUPPORT);
        access.acceptInvitation(recipient, invitation.id(), invitation.token());
        assertThat(access.resolve(recipient).permitsAt(restaurant, AccessPermission.REFUNDS_REQUEST)).isTrue();

        access.revokeMembership(platformAdmin, recipient, restaurant, AccessRole.SUPPORT);
        assertThat(access.resolve(recipient).permitsAt(restaurant, AccessPermission.REFUNDS_REQUEST)).isFalse();
        assertThatThrownBy(() -> access.acceptInvitation(recipient, invitation.id(), invitation.token()))
                .isInstanceOf(AccessDeniedException.class);
        assertThat(jdbc.queryForList("SELECT action FROM access_audit WHERE invitation_id = ?",
                String.class, invitation.id()))
                .containsExactlyInAnyOrder("INVITED", "GRANTED", "INVITATION_ACCEPTED");
    }

    private void copyFixtureTable(JdbcTemplate source, String table) {
        String select = "SELECT * FROM " + table;
        List<Object> parameters = List.of();
        if (table.equals("type") || table.equals("restaurant")) {
            select += " WHERE id <> ?";
            parameters = List.of(DEFAULT_ID);
        }
        List<Map<String, Object>> rows = source.query(select, (result, rowNumber) -> {
            var metadata = result.getMetaData();
            Map<String, Object> row = new LinkedHashMap<>();
            for (int column = 1; column <= metadata.getColumnCount(); column++) {
                Object value = switch (metadata.getColumnType(column)) {
                    case Types.TIME -> result.getObject(column, LocalTime.class);
                    case Types.TIMESTAMP -> result.getObject(column, LocalDateTime.class);
                    case Types.TIMESTAMP_WITH_TIMEZONE ->
                            new SqlParameterValue(Types.TIMESTAMP_WITH_TIMEZONE, result.getObject(column));
                    default -> result.getObject(column);
                };
                row.put(metadata.getColumnName(column).toLowerCase(Locale.ROOT), value);
            }
            return row;
        }, parameters.toArray());
        var target = new SimpleJdbcInsert(jdbc).withSchemaName("delivery").withTableName(table);
        for (var row : rows) {
            target.execute(row);
        }
        assertThat(jdbc.queryForObject("SELECT count(*) FROM (" + select + ") copied", Long.class,
                parameters.toArray())).isEqualTo((long) rows.size());
    }
}
