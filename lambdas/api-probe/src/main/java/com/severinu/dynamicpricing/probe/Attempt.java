package com.severinu.dynamicpricing.probe;

import java.util.Map;
import java.util.Set;

/**
 * One request an attacker could send, and the answers that mean the API stopped it.
 *
 * @param name             short id, used in logs and in the report
 * @param method           HTTP method
 * @param path             path and query, relative to the API base URL
 * @param headers          request headers, the forged token included
 * @param body             request body, null for none
 * @param blockedStatuses  statuses that count as stopped
 * @param forbiddenHeader  response header whose presence means the attempt got through, null for none
 */
record Attempt(String name, String method, String path, Map<String, String> headers, String body,
               Set<Integer> blockedStatuses, String forbiddenHeader) {

    static final Set<Integer> UNAUTHORIZED = Set.of(401);
    static final Set<Integer> REFUSED = Set.of(401, 403);
    static final Set<Integer> CLOSED = Set.of(401, 403, 404, 405);

    static Attempt get(String name, String path, Map<String, String> headers, Set<Integer> blocked) {
        return new Attempt(name, "GET", path, headers, null, blocked, null);
    }
}
