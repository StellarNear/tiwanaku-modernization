package com.apogames.tiwanaku.server;

import static org.junit.jupiter.api.Assertions.assertEquals;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.web.context.request.RequestContextHolder;
import org.springframework.web.context.request.ServletRequestAttributes;

class UserMessagesTest {
    @AfterEach void clearRequest() {
        RequestContextHolder.resetRequestAttributes();
    }

    private static void request(String acceptLanguage) {
        var request = new MockHttpServletRequest();
        if (acceptLanguage != null) request.addHeader("Accept-Language", acceptLanguage);
        RequestContextHolder.setRequestAttributes(new ServletRequestAttributes(request));
    }

    @Test void translatesOnlyForFrenchRequests() {
        String message = "There is no move to undo";
        assertEquals(message, UserMessages.localize(message));
        request(null);
        assertEquals(message, UserMessages.localize(message));
        request("en-US,fr;q=0.8");
        assertEquals(message, UserMessages.localize(message));
        request("fr-FR,fr;q=0.9");
        assertEquals("Aucun coup à annuler", UserMessages.localize(message));
        assertEquals("Unlisted message", UserMessages.localize("Unlisted message"));
    }

    @Test void translatesObviousExplanations() {
        assertEquals("Évident : la case verte doit valoir 3. Sa région de 5 cases contient déjà 1, 2, "
                        + "et ses voisines contiennent 4, 5, donc 3 est la seule valeur possible.",
                UserMessages.french("Obvious: the green cell must be 3. Its region of 5 cells already contains 1, 2, "
                        + "and its neighbors contain 4, 5, so 3 is the only value left."));
        assertEquals("Évident : la case verte doit valoir 2. Sa région de 4 cases contient déjà 1, 3, 4, "
                        + "donc 2 est la seule valeur possible.",
                UserMessages.french("Obvious: the green cell must be 2. Its region of 4 cells already contains 1, 3, 4, "
                        + "so 2 is the only value left."));
        assertEquals("Évident : la case verte doit valoir 1. Sa région de 2 cases est encore vide, "
                        + "et ses voisines contiennent 2, donc 1 est la seule valeur possible.",
                UserMessages.french("Obvious: the green cell must be 1. Its region of 2 cells its neighbors contain 2, "
                        + "so 1 is the only value left."));
        assertEquals("Évident : la case verte doit valoir 4. Sa région de 6 cases a encore besoin d'un 4, "
                        + "et toutes les autres cases vides de cette région touchent déjà un 4.",
                UserMessages.french("Obvious: the green cell must be 4. Its region of 6 cells still needs a 4, "
                        + "and every other empty cell of that region touches a 4."));
    }
}
