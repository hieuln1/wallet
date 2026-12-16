// nexxo-fp: e2f90334
package app.wallet.auth;

import app.wallet.common.CurrentUser;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Import;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;

/** A protected test endpoint that echoes the principal, the way ledger controllers read it. */
@TestConfiguration(proxyBeanMethods = false)
@Import(WhoAmI.Controller.class)
class WhoAmI {
    @RestController
    static class Controller {
        @GetMapping("/api/test/whoami")
        CurrentUser whoami(@AuthenticationPrincipal CurrentUser user) {
            return user;
        }
    }
}
