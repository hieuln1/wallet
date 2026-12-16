// nexxo-fp: 49ae76b4
package app.wallet.auth;

import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.web.SecurityFilterChain;

/** Stub: only health and static files are open. Task B completes it. */
@Configuration
class SecurityConfig {
    @Bean
    SecurityFilterChain filterChain(HttpSecurity http) {
        return http.authorizeHttpRequests(requests -> requests
                        .requestMatchers("/actuator/health", "/", "/index.html", "/assets/**", "/favicon.svg")
                        .permitAll()
                        .anyRequest()
                        .authenticated())
                .build();
    }
}
