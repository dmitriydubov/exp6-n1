package com.example.billing.adapter.web;

import static org.junit.jupiter.api.Assertions.assertEquals;

import com.example.billing.adapter.web.ApiViews.ErrorView;
import com.example.billing.application.BillingException;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.springframework.dao.CannotAcquireLockException;
import org.springframework.dao.QueryTimeoutException;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;

class ApiExceptionHandlerTest {

    @Test
    @DisplayName("AC-14, AC-42: maps UNAUTHORIZED to 401 and transient DB errors to 409")
    @Tag("risk-infra-errors")
    @Tag("risk-contract")
    void mapsUnauthorizedAndTransientDatabaseFailures() {
        ApiExceptionHandler handler = new ApiExceptionHandler();

        ResponseEntity<ErrorView> unauth = handler.handleBilling(
                BillingException.unauthorized("INVALID_SIGNATURE", "Gateway-Signature"));
        assertEquals(HttpStatus.UNAUTHORIZED, unauth.getStatusCode());
        assertEquals("INVALID_SIGNATURE", unauth.getBody().error());
        assertEquals("Gateway-Signature", unauth.getBody().detail());

        ResponseEntity<ErrorView> lockErr = handler.handleTransientDbFailure(
                new CannotAcquireLockException("lock busy"));
        assertEquals(HttpStatus.CONFLICT, lockErr.getStatusCode());
        assertEquals("CONCURRENT_MODIFICATION", lockErr.getBody().error());
        assertEquals("transaction", lockErr.getBody().detail());

        ResponseEntity<ErrorView> timeoutErr = handler.handleTransientDbFailure(
                new QueryTimeoutException("lock timeout"));
        assertEquals(HttpStatus.CONFLICT, timeoutErr.getStatusCode());
        assertEquals("CONCURRENT_MODIFICATION", timeoutErr.getBody().error());
        assertEquals("transaction", timeoutErr.getBody().detail());
    }
}
