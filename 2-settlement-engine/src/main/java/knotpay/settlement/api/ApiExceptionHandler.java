package knotpay.settlement.api;

import knotpay.settlement.application.IdempotencyConflictException;
import knotpay.settlement.application.NotADeadLetterException;
import knotpay.settlement.application.ResourceNotFoundException;
import knotpay.settlement.application.TransactionNotFoundException;
import knotpay.settlement.domain.InvalidRequestException;
import knotpay.settlement.domain.InvalidStateTransitionException;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.TypeMismatchException;
import org.springframework.dao.DataAccessResourceFailureException;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.HttpStatusCode;
import org.springframework.http.ProblemDetail;
import org.springframework.http.ResponseEntity;
import org.springframework.http.converter.HttpMessageNotReadableException;
import org.springframework.transaction.CannotCreateTransactionException;
import org.springframework.web.bind.MissingRequestHeaderException;
import org.springframework.web.bind.ServletRequestBindingException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;
import org.springframework.web.context.request.WebRequest;
import org.springframework.web.servlet.mvc.method.annotation.ResponseEntityExceptionHandler;

/**
 * Maps failures to RFC 9457 problem responses without leaking internals or request data.
 *
 * <p>Extends {@link ResponseEntityExceptionHandler} so that this class, and not Spring Boot's
 * default problem-details handler, answers the standard Spring MVC exceptions. Those keep their
 * usual status (404, 405, 415, ...); the three overrides below only replace the message with one
 * that tells the client what to fix, without echoing the rejected value.
 */
@RestControllerAdvice
public class ApiExceptionHandler extends ResponseEntityExceptionHandler {

    private static final Logger log = LoggerFactory.getLogger(ApiExceptionHandler.class);

    @ExceptionHandler(InvalidRequestException.class)
    ProblemDetail invalid(InvalidRequestException e) {
        ProblemDetail p = ProblemDetail.forStatusAndDetail(HttpStatus.BAD_REQUEST, "The request is invalid.");
        p.setTitle("Invalid request");
        p.setProperty("violations", e.violations());
        return p;
    }

    @Override
    protected ResponseEntity<Object> handleHttpMessageNotReadable(HttpMessageNotReadableException ex, HttpHeaders headers,
                                                                  HttpStatusCode status, WebRequest request) {
        return handleExceptionInternal(ex, malformed(), headers, HttpStatus.BAD_REQUEST, request);
    }

    @Override
    protected ResponseEntity<Object> handleTypeMismatch(TypeMismatchException ex, HttpHeaders headers,
                                                        HttpStatusCode status, WebRequest request) {
        return handleExceptionInternal(ex, malformed(), headers, HttpStatus.BAD_REQUEST, request);
    }

    @Override
    protected ResponseEntity<Object> handleServletRequestBindingException(ServletRequestBindingException ex,
                                                                          HttpHeaders headers, HttpStatusCode status,
                                                                          WebRequest request) {
        if (ex instanceof MissingRequestHeaderException missing) {
            ProblemDetail p = ProblemDetail.forStatusAndDetail(HttpStatus.BAD_REQUEST,
                    "Required header is missing: " + missing.getHeaderName());
            p.setTitle("Missing header");
            return handleExceptionInternal(ex, p, headers, HttpStatus.BAD_REQUEST, request);
        }
        return super.handleServletRequestBindingException(ex, headers, status, request);
    }

    private static ProblemDetail malformed() {
        ProblemDetail p = ProblemDetail.forStatusAndDetail(HttpStatus.BAD_REQUEST,
                "The request body or a parameter could not be parsed. amountMinor must be an integer"
                        + " number of minor units (not a string or a decimal), unknown fields are rejected,"
                        + " and transaction ids are UUIDs.");
        p.setTitle("Malformed request");
        return p;
    }

    @ExceptionHandler(IdempotencyConflictException.class)
    ProblemDetail conflict(IdempotencyConflictException e) {
        ProblemDetail p = ProblemDetail.forStatusAndDetail(HttpStatus.CONFLICT, e.getMessage());
        p.setTitle("Idempotency key reused with a different payload");
        return p;
    }

    @ExceptionHandler(InvalidStateTransitionException.class)
    ProblemDetail transition(InvalidStateTransitionException e) {
        ProblemDetail p = ProblemDetail.forStatusAndDetail(HttpStatus.CONFLICT, e.getMessage());
        p.setTitle("Invalid state transition");
        return p;
    }

    @ExceptionHandler(TransactionNotFoundException.class)
    ProblemDetail notFound(TransactionNotFoundException e) {
        ProblemDetail p = ProblemDetail.forStatusAndDetail(HttpStatus.NOT_FOUND, "Simulated transaction not found.");
        p.setTitle("Not found");
        return p;
    }

    @ExceptionHandler(ResourceNotFoundException.class)
    ProblemDetail resourceNotFound(ResourceNotFoundException e) {
        ProblemDetail p = ProblemDetail.forStatusAndDetail(HttpStatus.NOT_FOUND, e.getMessage());
        p.setTitle("Not found");
        return p;
    }

    @ExceptionHandler(NotADeadLetterException.class)
    ProblemDetail notADeadLetter(NotADeadLetterException e) {
        ProblemDetail p = ProblemDetail.forStatusAndDetail(HttpStatus.CONFLICT, e.getMessage());
        p.setTitle("Not a dead letter");
        return p;
    }

    @ExceptionHandler({DataAccessResourceFailureException.class, CannotCreateTransactionException.class})
    ProblemDetail databaseUnavailable(Exception e) {
        log.error("database unavailable: {}", e.getClass().getName());
        ProblemDetail p = ProblemDetail.forStatusAndDetail(HttpStatus.SERVICE_UNAVAILABLE,
                "The database is unavailable. Repeat the request later; a submission must keep its Idempotency-Key.");
        p.setTitle("Database unavailable");
        return p;
    }

    @ExceptionHandler(Exception.class)
    ProblemDetail unexpected(Exception e) {
        // Log the type only: messages from the driver can contain row values.
        log.error("unexpected error handling request: {}", e.getClass().getName());
        ProblemDetail p = ProblemDetail.forStatusAndDetail(HttpStatus.INTERNAL_SERVER_ERROR,
                "Internal error. If a submission was in progress, repeat it with the same Idempotency-Key.");
        p.setTitle("Internal error");
        return p;
    }
}
