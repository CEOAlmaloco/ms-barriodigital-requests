package cl.duoc.barriodigital.requests.application.usecase;

import cl.duoc.barriodigital.requests.TestFolios;
import cl.duoc.barriodigital.requests.infrastructure.config.ClockConfig;
import cl.duoc.barriodigital.requests.domain.MunicipalRequest;
import cl.duoc.barriodigital.requests.domain.RequestStatus;
import cl.duoc.barriodigital.requests.adapter.out.messaging.DomainEventRecorder;
import cl.duoc.barriodigital.requests.adapter.out.messaging.EventPublisher;
import cl.duoc.barriodigital.requests.adapter.out.messaging.RequestEventPayload;
import cl.duoc.barriodigital.requests.adapter.out.persistence.MunicipalRequestRepository;
import cl.duoc.barriodigital.requests.adapter.in.web.CallerContext;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.mockito.ArgumentCaptor;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.jdbc.test.autoconfigure.AutoConfigureTestDatabase;
import org.springframework.boot.data.jpa.test.autoconfigure.DataJpaTest;
import org.springframework.context.annotation.Import;
import org.springframework.test.context.TestPropertySource;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.web.server.ResponseStatusException;

import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.verifyNoMoreInteractions;

/** Transacciones reales en H2; no valida el entorno Oracle desplegado. */
@DataJpaTest
@AutoConfigureTestDatabase(replace = AutoConfigureTestDatabase.Replace.ANY)
@Transactional(propagation = Propagation.NOT_SUPPORTED)
@Import({RequestService.class, FolioCounterService.class, DomainEventRecorder.class, ClockConfig.class,
        NotificationPreferenceService.class})
@TestPropertySource(properties = "spring.jpa.hibernate.ddl-auto=create-drop")
class RequestStatusConcurrencyTest {

    @Autowired
    RequestService service;
    @Autowired
    MunicipalRequestRepository repository;
    @Autowired
    PlatformTransactionManager transactions;

    @MockitoBean
    EventPublisher publisher;

    @ParameterizedTest
    @CsvSource({"INGRESADO,ADMITIDO,email.admitted", "EN_TERRENO,RESUELTO,email.resolved",
            "EN_GESTION,EN_TERRENO,crew.ticket"})
    void dosIntentosDelMismoTramiteSoloPersistenYPublicanUnaTransicion(
            RequestStatus from, RequestStatus target, String type) throws Exception {
        MunicipalRequest initial = new MunicipalRequest("t", "d", "bache", "dir", "vecino");
        initial.assignFolio(TestFolios.unique());
        initial.assignTo("func-1", "Funcionario");
        initial.setStatus(from);
        MunicipalRequest created = repository.saveAndFlush(initial);
        String id = created.getId();
        CallerContext caller = new CallerContext("func-1", "Funcionario");
        CountDownLatch changed = new CountDownLatch(1);
        CountDownLatch commit = new CountDownLatch(1);
        CountDownLatch secondStarted = new CountDownLatch(1);
        var pool = Executors.newFixedThreadPool(2);
        try {
            var first = pool.submit(() -> new TransactionTemplate(transactions).execute(tx -> {
                service.changeStatus(id, target.name(), null, null, caller);
                changed.countDown();
                await(commit);
                return 200;
            }));
            assertTrue(changed.await(5, TimeUnit.SECONDS));
            var second = pool.submit(() -> {
                secondStarted.countDown();
                try {
                    service.changeStatus(id, target.name(), null, null, caller);
                    return 200;
                } catch (ResponseStatusException ex) {
                    assertEquals("No se puede pasar de " + target + " a " + target, ex.getReason());
                    return ex.getStatusCode().value();
                }
            });
            assertTrue(secondStarted.await(5, TimeUnit.SECONDS));
            // La primera transacción sigue abierta: la segunda no debe terminar aún.
            assertThrows(TimeoutException.class, () -> second.get(200, TimeUnit.MILLISECONDS));
            verifyNoInteractions(publisher);
            commit.countDown();
            assertEquals(200, first.get(5, TimeUnit.SECONDS));
            assertEquals(409, second.get(5, TimeUnit.SECONDS));
            assertEquals(target, repository.findById(id).orElseThrow().getStatus());
            // Son llamadas al publicador simulado, no recepciones verificadas en un broker.
            ArgumentCaptor<UUID> trace = ArgumentCaptor.forClass(UUID.class);
            RequestEventPayload payload = new RequestEventPayload(id, created.getFolio(), "bache", null, "dir", null, null);
            verify(publisher).publish(eq(type), eq(id), eq(payload), trace.capture());
            if (target == RequestStatus.EN_TERRENO || target == RequestStatus.RESUELTO) {
                verify(publisher).publish(eq(target == RequestStatus.EN_TERRENO ? "email.visit" : "certificate.resolved"),
                        eq(id), eq(payload), eq(trace.getValue()));
            }
            verifyNoMoreInteractions(publisher);
        } finally {
            commit.countDown();
            pool.shutdownNow();
            assertTrue(pool.awaitTermination(5, TimeUnit.SECONDS));
        }
    }

    private static void await(CountDownLatch latch) {
        try {
            if (!latch.await(5, TimeUnit.SECONDS)) {
                throw new IllegalStateException("La prueba no liberó la transacción");
            }
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException(ex);
        }
    }
}
