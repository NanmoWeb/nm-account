package run.halo.oauthregister.service;

import java.time.Duration;
import java.time.Instant;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import org.springframework.stereotype.Service;

/**
 * OAuth 验证票据：验证通过后颁发，注册提交时校验。
 * 服务端内存存储，TTL 30 分钟，注册成功后立即作废。
 */
@Service
public class OAuthTicketService {

    public static final String COOKIE_NAME = "halo_oauth_register_ticket";
    private static final Duration TICKET_TTL = Duration.ofMinutes(30);

    private final Map<String, Ticket> tickets = new ConcurrentHashMap<>();

    public String create(AccountIdentity identity) {
        cleanupExpired();
        String token = UUID.randomUUID().toString().replace("-", "");
        tickets.put(token, new Ticket(identity, Instant.now().plus(TICKET_TTL)));
        return token;
    }

    public AccountIdentity get(String token) {
        if (token == null || token.isBlank()) {
            return null;
        }
        Ticket ticket = tickets.get(token);
        if (ticket == null) {
            return null;
        }
        if (ticket.expiresAt().isBefore(Instant.now())) {
            tickets.remove(token);
            return null;
        }
        return ticket.identity();
    }

    public void invalidate(String token) {
        if (token != null && !token.isBlank()) {
            tickets.remove(token);
        }
    }

    private void cleanupExpired() {
        Instant now = Instant.now();
        tickets.entrySet().removeIf(entry -> entry.getValue().expiresAt().isBefore(now));
    }

    public record AccountIdentity(Long userId, String username, String realName) {
    }

    private record Ticket(AccountIdentity identity, Instant expiresAt) {
    }
}
