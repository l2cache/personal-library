package com.personallibrary.catalog;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doAnswer;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.multipart;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;

import com.personallibrary.AbstractIntegrationTest;
import com.personallibrary.TestPdfFactory;
import tools.jackson.databind.ObjectMapper;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.transaction.support.TransactionSynchronizationManager;

/**
 * While the model works, the upload holds neither a transaction nor a pooled connection: with a pool of three
 * connections, six uploads are all inside the vendor call at the same moment.
 */
@AutoConfigureMockMvc
@TestPropertySource(properties = {"spring.datasource.hikari.maximum-pool-size=3",
        "spring.datasource.hikari.connection-timeout=5000"})
class NoTransactionDuringModelCallIT extends AbstractIntegrationTest {

    private static final int UPLOADS = 6;

    @Autowired
    MockMvc mvc;
    @Autowired
    ObjectMapper json;
    @MockitoSpyBean
    IdentifyBookStubResponder responder;

    @Test
    void uploadsOverlapInTheVendorCallWithoutHoldingTransactionsOrConnections() throws Exception {
        CountDownLatch allInside = new CountDownLatch(UPLOADS);
        List<Boolean> transactionActive = new CopyOnWriteArrayList<>();
        doAnswer(invocation -> {
            transactionActive.add(TransactionSynchronizationManager.isActualTransactionActive());
            allInside.countDown();
            if (!allInside.await(30, TimeUnit.SECONDS)) {
                throw new IllegalStateException("The uploads did not overlap in the vendor call");
            }
            return invocation.callRealMethod();
        }).when(responder).respond(any());

        ExecutorService pool = Executors.newFixedThreadPool(UPLOADS);
        try {
            List<Future<Integer>> results = new ArrayList<>();
            for (int i = 0; i < UPLOADS; i++) {
                String marker = "overlap-" + i + "-" + System.nanoTime();
                results.add(pool.submit(() -> mvc.perform(multipart("/api/books").file(new MockMultipartFile("file",
                                marker + ".pdf", "application/pdf", TestPdfFactory.pdf(1, marker))))
                        .andReturn().getResponse().getStatus()));
            }
            for (Future<Integer> result : results) {
                assertThat(result.get(60, TimeUnit.SECONDS)).isEqualTo(201);
            }
        } finally {
            pool.shutdownNow();
        }
        assertThat(transactionActive).hasSize(UPLOADS).containsOnly(false);
    }
}
