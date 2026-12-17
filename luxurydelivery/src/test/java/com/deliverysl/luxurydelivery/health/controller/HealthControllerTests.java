package com.deliverysl.luxurydelivery.health.controller;

import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;

import javax.sql.DataSource;
import java.sql.Connection;
import java.sql.SQLException;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.mockito.Mockito.*;

class HealthControllerTests {

    @Test
    void livenessDoesNotUseTheDatabase() {
        DataSource dataSource = mock(DataSource.class);

        assertEquals(HttpStatus.NO_CONTENT, new HealthController(dataSource).live().getStatusCode());
        verifyNoInteractions(dataSource);
    }

    @Test
    void readinessValidatesAndClosesTheConnection() throws SQLException {
        DataSource dataSource = mock(DataSource.class);
        Connection connection = mock(Connection.class);
        when(dataSource.getConnection()).thenReturn(connection);
        when(connection.isValid(2)).thenReturn(true, false);
        HealthController controller = new HealthController(dataSource);

        assertEquals(HttpStatus.NO_CONTENT, controller.ready().getStatusCode());
        assertEquals(HttpStatus.SERVICE_UNAVAILABLE, controller.ready().getStatusCode());
        verify(connection, times(2)).close();
    }

    @Test
    void readinessDoesNotExposeDatabaseErrors() throws SQLException {
        DataSource dataSource = mock(DataSource.class);
        when(dataSource.getConnection()).thenThrow(new SQLException("Internal connection details"));

        var response = new HealthController(dataSource).ready();
        assertEquals(HttpStatus.SERVICE_UNAVAILABLE, response.getStatusCode());
        assertEquals("no-store", response.getHeaders().getCacheControl());
        assertNull(response.getBody());
    }
}
