package com.recruitment.applicationservice.exception;

/** The hire was sent to candidate-service but no answer came back, so it may or may not have been saved there. */
public class HireNotConfirmedException extends ServiceUnavailableException {

    public HireNotConfirmedException(String message) {
        super(message);
    }
}
