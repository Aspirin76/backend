package tw.edu.survey.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZonedDateTime;
import java.util.List;

import org.junit.jupiter.api.Test;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.boot.test.context.runner.WebApplicationContextRunner;
import org.springframework.data.domain.Pageable;
import org.springframework.scheduling.annotation.ScheduledAnnotationBeanPostProcessor;
import org.springframework.scheduling.config.CronTask;
import org.springframework.scheduling.support.SimpleTriggerContext;

import tw.edu.survey.dao.QuizDao;

class QuizTrashCleanupTest {
    @Test
    void registersTheDailyTriggerForThreeInTaipei() {
        context(mock(QuizDao.class), mock(QuizPurgeService.class)).run(application -> {
            var scheduler = application.getBean(ScheduledAnnotationBeanPostProcessor.class);
            var tasks = scheduler.getScheduledTasks();
            assertThat(tasks).hasSize(1);
            var task = tasks.iterator().next().getTask();
            assertThat(task).isInstanceOf(CronTask.class);
            var trigger = ((CronTask) task).getTrigger();
            var taipei = ZoneId.of("Asia/Taipei");
            Instant before = ZonedDateTime.of(2027, 1, 15, 2, 59, 0, 0, taipei).toInstant();
            Instant next = trigger.nextExecution(new SimpleTriggerContext(before, before, before));
            assertThat(next.atZone(taipei)).isEqualTo(ZonedDateTime.of(2027, 1, 15, 3, 0, 0, 0, taipei));
            Instant following = trigger.nextExecution(new SimpleTriggerContext(next, next, next));
            assertThat(following.atZone(taipei)).isEqualTo(ZonedDateTime.of(2027, 1, 16, 3, 0, 0, 0, taipei));
        });
    }

    @Test
    void applicationReadyEventRunsTheCatchUpSweep() {
        var quizzes = mock(QuizDao.class);
        var purge = mock(QuizPurgeService.class);
        when(quizzes.findExpiredTrashIds(any(), eq(0L), any(Pageable.class))).thenReturn(List.of(42L));
        when(quizzes.findExpiredTrashIds(any(), eq(42L), any(Pageable.class))).thenReturn(List.of());

        context(quizzes, purge).run(application -> {
            var source = application.getSourceApplicationContext();
            source.publishEvent(new ApplicationReadyEvent(new SpringApplication(QuizTrashCleanup.class),
                    new String[0], source, Duration.ZERO));
            verify(purge).purgeExpired(eq(42L), any());
            verify(quizzes).findExpiredTrashIds(any(), eq(42L), any(Pageable.class));
        });
    }

    private WebApplicationContextRunner context(QuizDao quizzes, QuizPurgeService purge) {
        return new WebApplicationContextRunner().withUserConfiguration(QuizTrashCleanup.class)
                .withBean(QuizDao.class, () -> quizzes)
                .withBean(QuizPurgeService.class, () -> purge)
                .withPropertyValues("survey.trash.cleanup.enabled=true");
    }
}
