package retrievaleval;

import com.personallibrary.model.ClassificationGateway;
import com.personallibrary.model.EmbeddingGateway;
import com.personallibrary.model.GenerationGateway;
import com.personallibrary.model.PromptRepository;
import com.personallibrary.processing.EmbeddingSpaces;
import com.personallibrary.retrieval.PassageRetriever;
import com.personallibrary.retrieval.PassageSearch;
import com.personallibrary.retrieval.ScopeResolver;

import org.springframework.jdbc.core.simple.JdbcClient;

/**
 * The application's own beans the evaluation calls: the real passage search and retriever (the baseline is what users
 * get), the model gateways and the database.
 *
 * @param stubProfile true under the offline stub profile (no vendor family check, nothing leaves the machine)
 */
record Services(JdbcClient jdbc, EmbeddingSpaces spaces, EmbeddingGateway embeddings, GenerationGateway generation,
        ClassificationGateway classification, PassageSearch search, PassageRetriever retriever, ScopeResolver resolver,
        PromptRepository promptRepository, boolean stubProfile) {
}
