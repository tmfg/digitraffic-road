package fi.livi.digitraffic.tie.conf;

import static fi.livi.digitraffic.tie.controller.maintenance.MaintenanceTrackingControllerV1.API_MAINTENANCE_V1_TRACKING_ROUTES;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.time.Duration;
import java.time.Instant;

import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.web.servlet.HandlerMapping;

class MaintenanceTrackingRoutesConcurrencyInterceptorTest {
    private final MaintenanceTrackingRoutesConcurrencyInterceptor interceptor =
        new MaintenanceTrackingRoutesConcurrencyInterceptor(24, Duration.ofHours(2));

    @Test
    void rejectsWhenHoursRunOutAndReleasesHoursAfterCompletion() {
        final MockHttpServletRequest acceptedRequest = longEndTimeRequest();
        final MockHttpServletResponse acceptedResponse = new MockHttpServletResponse();
        final MockHttpServletResponse rejectedResponse = new MockHttpServletResponse();

        assertTrue(interceptor.preHandle(acceptedRequest, acceptedResponse, this));
        assertFalse(interceptor.preHandle(longEndTimeRequest(), rejectedResponse, this));
        assertEquals(429, rejectedResponse.getStatus());
        assertEquals("5", rejectedResponse.getHeader("Retry-After"));
        // Only 1 h left
        assertFalse(interceptor.preHandle(endTimeRequest(Duration.ofHours(3)), new MockHttpServletResponse(), this));

        interceptor.afterCompletion(acceptedRequest, acceptedResponse, this, null);

        assertTrue(interceptor.preHandle(longEndTimeRequest(), new MockHttpServletResponse(), this));
    }

    @Test
    void allowsMoreShortRequestsThanLongOnesInParallel() {
        for (int i = 0; i < 8; i++) {
            assertTrue(interceptor.preHandle(endTimeRequest(Duration.ofMinutes(170)), new MockHttpServletResponse(), this));
        }
        assertFalse(interceptor.preHandle(endTimeRequest(Duration.ofHours(3)), new MockHttpServletResponse(), this));
    }

    @Test
    void limitsLongRequestsRegardlessOfArea() {
        assertTrue(interceptor.preHandle(longEndTimeRequest(), new MockHttpServletResponse(), this));

        final MockHttpServletRequest offsetRequest = routesRequest();
        offsetRequest.addParameter("endFrom", "2026-12-18T00:00+02:00[Europe/Helsinki]");
        offsetRequest.addParameter("endBefore", "2026-12-18T20:00Z");
        assertFalse(interceptor.preHandle(offsetRequest, new MockHttpServletResponse(), this));

        final MockHttpServletRequest createdRequest = routesRequest();
        createdRequest.addParameter("createdAfter", Instant.now().minus(Duration.ofHours(20)).toString());
        assertFalse(interceptor.preHandle(createdRequest, new MockHttpServletResponse(), this));

        // Service rounds coordinates outwards, so a nearly whole-Finland area is as heavy as the default
        final MockHttpServletRequest areaRequest = longEndTimeRequest();
        areaRequest.addParameter("xMin", "20");
        assertFalse(interceptor.preHandle(areaRequest, new MockHttpServletResponse(), this));
    }

    @Test
    void doesNotLimitShortOrDefaultRequests() {
        assertTrue(interceptor.preHandle(longEndTimeRequest(), new MockHttpServletResponse(), this));

        assertTrue(interceptor.preHandle(routesRequest(), new MockHttpServletResponse(), this));

        final MockHttpServletRequest shortRequest = routesRequest();
        shortRequest.addParameter("endFrom", Instant.now().minus(Duration.ofHours(1)).toString());
        assertTrue(interceptor.preHandle(shortRequest, new MockHttpServletResponse(), this));

        // Long end time window but short created window -> query is small
        final MockHttpServletRequest shortCreatedRequest = longEndTimeRequest();
        shortCreatedRequest.addParameter("createdAfter", Instant.now().minus(Duration.ofMinutes(10)).toString());
        assertTrue(interceptor.preHandle(shortCreatedRequest, new MockHttpServletResponse(), this));

        // Short window in the past
        final MockHttpServletRequest pastRequest = routesRequest();
        pastRequest.addParameter("endFrom", Instant.now().minus(Duration.ofHours(6)).toString());
        pastRequest.addParameter("endBefore", Instant.now().minus(Duration.ofHours(5)).toString());
        assertTrue(interceptor.preHandle(pastRequest, new MockHttpServletResponse(), this));

        // Upper limit in the future is counted only up to now -> 1.5 h
        final MockHttpServletRequest futureRequest = routesRequest();
        futureRequest.addParameter("endFrom", Instant.now().minus(Duration.ofMinutes(90)).toString());
        futureRequest.addParameter("endBefore", Instant.now().plus(Duration.ofHours(10)).toString());
        assertTrue(interceptor.preHandle(futureRequest, new MockHttpServletResponse(), this));

        final MockHttpServletRequest invalidRequest = routesRequest();
        invalidRequest.addParameter("endFrom", "invalid");
        assertTrue(interceptor.preHandle(invalidRequest, new MockHttpServletResponse(), this));
    }

    @Test
    void longWindowReservesAtMost24Hours() {
        final MaintenanceTrackingRoutesConcurrencyInterceptor largePoolInterceptor =
            new MaintenanceTrackingRoutesConcurrencyInterceptor(48, Duration.ofHours(2));

        // 30 h up to now (future endBefore is counted up to now) -> capped to 24 h
        final MockHttpServletRequest longRequest = routesRequest();
        longRequest.addParameter("endFrom", Instant.now().minus(Duration.ofHours(30)).toString());
        longRequest.addParameter("endBefore", Instant.now().plus(Duration.ofHours(10)).toString());
        assertTrue(largePoolInterceptor.preHandle(longRequest, new MockHttpServletResponse(), this));
        // 24 h left
        assertTrue(largePoolInterceptor.preHandle(endTimeRequest(Duration.ofHours(24)), new MockHttpServletResponse(), this));
    }

    @Test
    void requestWithoutLowerLimitReservesWholePool() {
        final MaintenanceTrackingRoutesConcurrencyInterceptor largePoolInterceptor =
            new MaintenanceTrackingRoutesConcurrencyInterceptor(48, Duration.ofHours(2));

        // Only createdBefore -> all data in the database
        final MockHttpServletRequest createdBeforeRequest = routesRequest();
        createdBeforeRequest.addParameter("createdBefore", Instant.now().plus(Duration.ofHours(10)).toString());
        final MockHttpServletResponse createdBeforeResponse = new MockHttpServletResponse();
        assertTrue(largePoolInterceptor.preHandle(createdBeforeRequest, createdBeforeResponse, this));
        assertFalse(largePoolInterceptor.preHandle(endTimeRequest(Duration.ofHours(3)), new MockHttpServletResponse(), this));

        largePoolInterceptor.afterCompletion(createdBeforeRequest, createdBeforeResponse, this, null);
        assertTrue(largePoolInterceptor.preHandle(longEndTimeRequest(), new MockHttpServletResponse(), this));
    }

    @Test
    void zeroThresholdLimitsDefaultRequests() {
        final MaintenanceTrackingRoutesConcurrencyInterceptor allLimitingInterceptor =
            new MaintenanceTrackingRoutesConcurrencyInterceptor(1, Duration.ZERO);

        // Default and endBefore-only requests use the service's 1 h default window
        assertTrue(allLimitingInterceptor.preHandle(routesRequest(), new MockHttpServletResponse(), this));

        final MockHttpServletRequest endBeforeRequest = routesRequest();
        endBeforeRequest.addParameter("endBefore", Instant.now().minus(Duration.ofHours(5)).toString());
        assertFalse(allLimitingInterceptor.preHandle(endBeforeRequest, new MockHttpServletResponse(), this));
    }

    private static MockHttpServletRequest longEndTimeRequest() {
        return endTimeRequest(Duration.ofHours(23));
    }

    private static MockHttpServletRequest endTimeRequest(final Duration window) {
        final MockHttpServletRequest request = routesRequest();
        final Instant endBefore = Instant.now();
        request.addParameter("endFrom", endBefore.minus(window).toString());
        request.addParameter("endBefore", endBefore.toString());
        return request;
    }

    private static MockHttpServletRequest routesRequest() {
        final MockHttpServletRequest request = new MockHttpServletRequest();
        request.setRequestURI(API_MAINTENANCE_V1_TRACKING_ROUTES);
        request.setAttribute(HandlerMapping.BEST_MATCHING_PATTERN_ATTRIBUTE, API_MAINTENANCE_V1_TRACKING_ROUTES);
        return request;
    }
}
