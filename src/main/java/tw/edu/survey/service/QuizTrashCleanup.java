package tw.edu.survey.service;

import static tw.edu.survey.service.QuizPurgeService.TRASH_RETENTION_DAYS;

import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.time.temporal.ChronoUnit;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.boot.autoconfigure.condition.ConditionalOnWebApplication;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.event.EventListener;
import org.springframework.data.domain.PageRequest;
import org.springframework.scheduling.annotation.EnableScheduling;
import org.springframework.scheduling.annotation.Scheduled;

import tw.edu.survey.dao.QuizDao;

@Configuration(proxyBeanMethods = false)
@EnableScheduling
@ConditionalOnWebApplication(type = ConditionalOnWebApplication.Type.SERVLET)
@ConditionalOnProperty(name = "survey.trash.cleanup.enabled", havingValue = "true", matchIfMissing = true)
public class QuizTrashCleanup {
    private static final Logger LOG = LoggerFactory.getLogger(QuizTrashCleanup.class);
    private static final PageRequest BATCH = PageRequest.of(0, 100);

    private final QuizDao quizzes;
    private final QuizPurgeService purge;

    QuizTrashCleanup(QuizDao quizzes, QuizPurgeService purge) {
        this.quizzes = quizzes;
        this.purge = purge;
    }

    @EventListener(ApplicationReadyEvent.class)
    @Scheduled(cron = "0 0 3 * * *", zone = "Asia/Taipei")
    public void cleanExpired() {
        var cutoff = LocalDateTime.now(ZoneOffset.UTC).truncatedTo(ChronoUnit.MILLIS).minusDays(TRASH_RETENTION_DAYS);
        try {
            long afterId = 0;
            while (true) {
                var ids = quizzes.findExpiredTrashIds(cutoff, afterId, BATCH);
                if (ids.isEmpty()) {
                    return;
                }
                for (long id : ids) {
                    try {
                        if (purge.purgeExpired(id, cutoff)) {
                            LOG.info("Purged expired quiz {}", id);
                        }
                    } catch (RuntimeException failure) {
                        LOG.warn("Failed to purge expired quiz {}; the next cleanup will retry", id, failure);
                    }
                }
                afterId = ids.getLast();
            }
        } catch (RuntimeException failure) {
            LOG.error("Could not scan for expired quizzes; the next cleanup will retry", failure);
        }
    }
}
