package com.personallibrary.catalog;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

import com.personallibrary.AbstractIntegrationTest;
import com.personallibrary.LibraryFixture;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.test.web.servlet.MockMvc;
import tools.jackson.databind.ObjectMapper;

/** Who counts as one author when books are set side by side: the author unit of a book. */
@AutoConfigureMockMvc
class AuthorUnitsIT extends AbstractIntegrationTest {

    @Autowired
    MockMvc mvc;
    @Autowired
    ObjectMapper json;
    @Autowired
    AuthorUnits units;

    private UUID book(String title, String... authors) throws Exception {
        return new LibraryFixture(mvc, json).upload(title + " " + System.nanoTime(), List.of(authors), List.of());
    }

    private List<List<UUID>> groups(UUID... books) {
        return units.unitsOf(List.of(books)).stream().map(AuthorUnits.Unit::bookIds).toList();
    }

    @Test
    void caseAccentsAndSpacingDoNotMakeAuthorsDifferent() throws Exception {
        String u = Long.toString(System.nanoTime(), 36);
        UUID a = book("Accent", "José  García " + u);
        UUID b = book("Plain", "JOSE GARCIA " + u);
        UUID other = book("Other", "José García Márquez " + u);

        assertThat(groups(a, b, other)).containsExactly(List.of(a, b), List.of(other));
    }

    @Test
    void punctuationInInitialsDoesNotMatterButANameVariantIsAnotherAuthor() throws Exception {
        String u = Long.toString(System.nanoTime(), 36);
        UUID dotted = book("Dotted", "J.R.R. Tolkien " + u);
        UUID spaced = book("Spaced", "J. R. R. Tolkien " + u);
        UUID full = book("Full", "John Ronald Reuel Tolkien " + u);

        assertThat(groups(dotted, spaced, full)).containsExactly(List.of(dotted, spaced), List.of(full));
    }

    @Test
    void theOrderOfCoAuthorsDoesNotMatterAndACoAuthoredBookIsAUnitOfItsOwn() throws Exception {
        String u = Long.toString(System.nanoTime(), 36);
        UUID ab = book("Together", "Anna " + u, "Boris " + u);
        UUID ba = book("Reversed", "Boris " + u, "Anna " + u);
        UUID a = book("Alone", "Anna " + u);
        UUID abc = book("Three", "Anna " + u, "Boris " + u, "Cora " + u);

        List<AuthorUnits.Unit> result = units.unitsOf(List.of(ab, ba, a, abc));

        assertThat(result).extracting(AuthorUnits.Unit::bookIds).containsExactly(List.of(ab, ba), List.of(a), List.of(abc));
        assertThat(result.get(0).authorNames()).containsExactly("Anna " + u, "Boris " + u);
        assertThat(result.get(2).authorNames()).hasSize(3);
    }

    @Test
    void aBookWithoutAuthorsIsAUnitOfItsOwnAndHasNoNames() throws Exception {
        UUID first = book("Nameless");
        UUID second = book("Nameless");
        mvc.perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders.patch("/api/books/" + first)
                .contentType("application/json").content("{\"authors\":[]}"));
        mvc.perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders.patch("/api/books/" + second)
                .contentType("application/json").content("{\"authors\":[]}"));

        List<AuthorUnits.Unit> result = units.unitsOf(List.of(first, second));

        assertThat(result).hasSize(2);
        assertThat(result).allSatisfy(unit -> assertThat(unit.authorNames()).isEmpty());
        assertThat(result.get(0).key()).isEqualTo("book:" + first);
    }

    @Test
    void anIdThatIsNoBookIsAUnitOfItsOwnAndTheListIsEmptyForNoIds() {
        UUID nothing = UUID.randomUUID();

        assertThat(units.unitsOf(List.of(nothing))).singleElement().satisfies(u -> {
            assertThat(u.authorNames()).isEmpty();
            assertThat(u.bookIds()).containsExactly(nothing);
        });
        assertThat(units.unitsOf(List.of())).isEmpty();
        assertThat(units.countUnits(List.of(), 2)).isZero();
    }

    @Test
    void unitsAreCountedInTheDatabaseAndTheCountStopsAtTheLimit() throws Exception {
        String u = Long.toString(System.nanoTime(), 36);
        List<UUID> books = new ArrayList<>();
        books.add(book("One", "Same " + u));
        books.add(book("Two", "same " + u));
        assertThat(units.countUnits(books, 2)).isEqualTo(1);

        books.add(book("Three", "Another " + u));
        books.add(book("Four", "Third " + u));
        assertThat(units.countUnits(books, 2)).isEqualTo(2);
        assertThat(units.countUnits(books, 10)).isEqualTo(3);
        assertThat(units.countUnits(books, 1)).isEqualTo(1);
    }
}
