// nexxo-fp: 0cd80e4c
package app.wallet.common;

import java.util.UUID;

/** The signed-in user; the Spring Security principal. */
public record CurrentUser(UUID id, String handle) {}
