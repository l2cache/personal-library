package com.personallibrary.conversation;

/**
 * Thrown by the consumer of an answer's events when the reader went away. It stops the answer (the model call is
 * cancelled and logged as such) and the message is stored as cancelled with the text written so far.
 */
public class ClientDisconnectedException extends RuntimeException {

    public ClientDisconnectedException(Throwable cause) {
        super("The reader of the answer went away", cause);
    }
}
