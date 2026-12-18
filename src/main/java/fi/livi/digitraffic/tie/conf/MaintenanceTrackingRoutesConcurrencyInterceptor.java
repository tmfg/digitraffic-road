package fi.livi.digitraffic.tie.conf;

import static fi.livi.digitraffic.tie.controller.maintenance.MaintenanceTrackingControllerV1.API_MAINTENANCE_V1_TRACKING_ROUTES;
import static fi.livi.digitraffic.tie.service.maintenance.v1.MaintenanceTrackingWebDataServiceV1.DEFAULT_HOURS_OF_HISTORY;

import java.time.Duration;
import java.time.Instant;
import java.time.format.DateTimeFormatter;
import java.time.format.DateTimeParseException;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.Semaphore;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpStatus;
import org.springframework.web.servlet.HandlerInterceptor;
import org.springframework.web.servlet.HandlerMapping;

import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;

/**
 * Protects the instance from running too many long maintenance tracking routes queries at the same time.
 * <p>
 * A 24 h whole-Finland query can return over 300k routes and use ~1 GB of heap. In a test, 8 such queries
 * in parallel ran the instance out of memory, while 4 worked.
 * <p>
 * How it works:
 * <ul>
 *     <li>Queries with a time window of at most {@code longQueryThreshold} are not limited at all.
 *     This covers the default 1 h query and regular {@code createdAfter} polling.
 *     Only the part of the window up to now is counted, because there is no data in the future.</li>
 *     <li>Longer queries reserve as many hours as their time window covers, rounded up to started hours
 *     (e.g. 2 h 10 min reserves 3 h, 24 h reserves 24 h), from a shared pool of {@code maxConcurrentHours}.
 *     With 84 h this allows e.g. 3 x 24 h and some shorter queries, 7 x 12 h or 28 x 3 h queries at the same time.</li>
 *     <li>If there are not enough free hours, the query is rejected at once with 429 and a Retry-After header.</li>
 *     <li>The hours are released when the request completes.</li>
 * </ul>
 * The pool limits only queries running at the same time. When there is little data (e.g. in summer),
 * queries finish fast and release their hours quickly, so the limit is rarely reached. During heavy snowfall
 * queries take longer and the limit is reached sooner.
 * <p>
 * The area is not checked, because route density varies a lot by area (southern Finland has most of the routes)
 * and the service rounds coordinates outwards. Long queries for small areas are fast, so they hold their hours
 * only for a short time.
 */
public class MaintenanceTrackingRoutesConcurrencyInterceptor implements HandlerInterceptor {
    private static final Logger log = LoggerFactory.getLogger(MaintenanceTrackingRoutesConcurrencyInterceptor.class);
    private static final String RESERVED_HOURS_ATTRIBUTE = MaintenanceTrackingRoutesConcurrencyInterceptor.class.getName() + ".reservedHours";
    private static final String RETRY_AFTER_SECONDS = "5";
    /** Longest window between given limits, the controller rejects longer ones with 400 */
    private static final Duration MAX_QUERY_WINDOW = Duration.ofHours(24);

    private final int maxConcurrentHours;
    /** Free hours in the pool */
    private final Semaphore hours;
    private final Duration longQueryThreshold;

    /**
     * @param maxConcurrentHours Size of the hour pool shared by long queries running at the same time in this instance.
     *                           E.g. 84 allows three 24 h queries and some shorter ones at the same time.
     * @param longQueryThreshold Queries with a time window longer than this are limited. Shorter ones are never limited.
     */
    public MaintenanceTrackingRoutesConcurrencyInterceptor(final int maxConcurrentHours, final Duration longQueryThreshold) {
        this.maxConcurrentHours = maxConcurrentHours;
        this.hours = new Semaphore(maxConcurrentHours);
        this.longQueryThreshold = longQueryThreshold;
    }

    /**
     * Reserves hours for a long routes query before the controller runs.
     *
     * @return true when the query can continue, false when it was rejected with 429
     */
    @Override
    public boolean preHandle(
        final HttpServletRequest request,
        final HttpServletResponse response,
        final Object handler) {

        final int hoursToReserve = getHoursToReserve(request);
        if (hoursToReserve == 0) {
            return true;
        }

        if (hours.tryAcquire(hoursToReserve)) {
            request.setAttribute(RESERVED_HOURS_ATTRIBUTE, hoursToReserve);
            return true;
        }

        log.warn("method=preHandle Rejecting concurrent long maintenance tracking routes request hours={} availableHours={} query={}",
            hoursToReserve, hours.availablePermits(), request.getQueryString());
        response.setHeader("Retry-After", RETRY_AFTER_SECONDS);
        response.setStatus(HttpStatus.TOO_MANY_REQUESTS.value());
        return false;
    }

    /**
     * Releases the hours reserved in {@link #preHandle}. Spring calls this also when the controller throws an exception.
     * The attribute is removed first, so the hours are never released twice.
     */
    @Override
    public void afterCompletion(
        final HttpServletRequest request,
        final HttpServletResponse response,
        final Object handler,
        final Exception exception) {

        if (request.getAttribute(RESERVED_HOURS_ATTRIBUTE) instanceof final Integer reservedHours) {
            request.removeAttribute(RESERVED_HOURS_ATTRIBUTE);
            hours.release(reservedHours);
        }
    }

    /**
     * Calculates how many hours the query must reserve.
     *
     * @return 0 when the query is not limited (other path, short window or invalid time parameters),
     *         the whole pool when the query has no lower time limit,
     *         otherwise the started hours of the time window, at most {@code maxConcurrentHours}
     */
    private int getHoursToReserve(final HttpServletRequest request) {
        if (!API_MAINTENANCE_V1_TRACKING_ROUTES.equals(request.getAttribute(HandlerMapping.BEST_MATCHING_PATTERN_ATTRIBUTE))) {
            return 0;
        }

        try {
            final Duration window = getQueryWindow(request);
            if (window == null) {
                // E.g. only createdBefore: the query covers all data in the database, so it runs alone
                return maxConcurrentHours;
            }
            if (window.compareTo(longQueryThreshold) <= 0) {
                return 0;
            }
            final long startedHours = window.minusNanos(1).toHours() + 1;
            // If the pool is configured smaller than 24 h, a larger query reserves the whole pool and runs alone
            // instead of always getting 429
            return (int) Math.min(startedHours, maxConcurrentHours);
        } catch (final DateTimeParseException e) {
            // Same parser as the controller uses, so invalid values are rejected there with 400
            return 0;
        }
    }

    /**
     * Returns the length of the time window the query covers, using the same defaults as
     * {@code MaintenanceTrackingWebDataServiceV1.findMaintenanceTrackingRoutes}.
     * <ul>
     *     <li>The query is limited by both end time ({@code endFrom}-{@code endBefore}) and created time
     *     ({@code createdAfter}-{@code createdBefore}), so the shorter one decides the size.</li>
     *     <li>Upper limits are capped to now, because there is no data in the future.
     *     A missing upper limit means now.</li>
     *     <li>Without created parameters a missing {@code endFrom} defaults to
     *     {@code DEFAULT_HOURS_OF_HISTORY} before {@code endBefore} (or now).</li>
     *     <li>A range without a lower limit does not limit the size.</li>
     *     <li>The result is at most {@link #MAX_QUERY_WINDOW}.</li>
     * </ul>
     * The result is zero or negative when the whole window is in the future.
     *
     * @return null when neither range has a lower limit (e.g. only {@code createdBefore}). The controller
     *         does not validate this case and the query covers all data in the database.
     *
     * @throws DateTimeParseException if a time parameter is invalid
     */
    private static Duration getQueryWindow(final HttpServletRequest request) {
        final Instant now = Instant.now();
        final Instant endFrom = parseInstant(request, "endFrom");
        final Instant endBefore = parseInstant(request, "endBefore");
        final Instant createdAfter = parseInstant(request, "createdAfter");
        final Instant createdBefore = parseInstant(request, "createdBefore");
        final boolean createdGiven = createdAfter != null || createdBefore != null;

        final Instant endLower = endFrom != null || createdGiven ?
                                 endFrom :
                                 (endBefore != null ? endBefore : now).minus(Duration.ofHours(DEFAULT_HOURS_OF_HISTORY));

        if (endLower == null && createdAfter == null) {
            return null;
        }

        final Duration endWindow = endLower != null ? Duration.between(endLower, capToNow(endBefore, now)) : MAX_QUERY_WINDOW;
        final Duration createdWindow = createdAfter != null ? Duration.between(createdAfter, capToNow(createdBefore, now)) : MAX_QUERY_WINDOW;
        return Collections.min(List.of(endWindow, createdWindow, MAX_QUERY_WINDOW));
    }

    private static Instant capToNow(final Instant upperLimit, final Instant now) {
        return upperLimit == null || upperLimit.isAfter(now) ? now : upperLimit;
    }

    /**
     * Parses an ISO date-time parameter the same way as the controller's {@code @DateTimeFormat(iso = DATE_TIME)}.
     *
     * @return null if the parameter is missing or blank
     * @throws DateTimeParseException if the value is invalid
     */
    private static Instant parseInstant(final HttpServletRequest request, final String parameterName) {
        final String parameterValue = request.getParameter(parameterName);
        return parameterValue == null || parameterValue.isBlank() ? null : DateTimeFormatter.ISO_DATE_TIME.parse(parameterValue, Instant::from);
    }
}
