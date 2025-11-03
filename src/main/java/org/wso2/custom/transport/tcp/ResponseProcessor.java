package org.wso2.custom.transport.tcp;

import org.apache.axiom.om.OMAbstractFactory;
import org.apache.axiom.om.OMElement;
import org.apache.axiom.om.OMFactory;
import org.apache.axiom.om.OMNamespace;
import org.apache.axiom.om.util.AXIOMUtil;
import org.apache.axiom.soap.SOAPEnvelope;
import org.apache.axiom.soap.SOAPFactory;
import org.apache.axiom.soap.impl.llom.soap11.SOAP11Factory;
import org.apache.axis2.AxisFault;
import org.apache.axis2.context.MessageContext;
import org.apache.axis2.engine.AxisEngine;
import org.apache.commons.logging.Log;
import org.apache.commons.logging.LogFactory;

import javax.xml.namespace.QName;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.ThreadFactory;

/**
 * Handles response processing for TCP transport including SOAP envelope creation and AxisEngine integration.
 */
public class ResponseProcessor {
    private static final Log log = LogFactory.getLog(ResponseProcessor.class);
    private final ExecutorService responseProcessingExecutor;
    private final CustomTCPTransportSenderNIO transportSender;

    public static final String DEFAULT_EVENT_TYPE = "Authentication";
    private static final String ERROR_CODE = "100";
    private static final String EVENT_CODE = "1";
    private static final String AEON_ERROR_CODE = "207";
    
    public ResponseProcessor(CustomTCPTransportSenderNIO transportSender) {
        this.transportSender = transportSender;
        ThreadFactory namedThreadFactory = new ThreadFactory() {
            private final ThreadFactory defaultFactory = Executors.defaultThreadFactory();
            private int threadCount = 0;

            @Override
            public Thread newThread(Runnable r) {
                Thread thread = defaultFactory.newThread(r);
                thread.setName("Custom-TCP-Transport-ResponseProcessor-" + threadCount++);
                return thread;
            }
        };
        this.responseProcessingExecutor = Executors.newFixedThreadPool(TCPConstants.RESPONSE_PROCESSING_THREAD_COUNT, namedThreadFactory);
        log.info("ResponseProcessor initialized with 500 threads");
    }
    /**
     * Process response asynchronously
     */
    public void processResponse(SessionData sessionData, String response) throws AxisFault {
        responseProcessingExecutor.submit(() -> {
            try {
                if (log.isDebugEnabled()) {
                    log.debug("Processing response for session: " + sessionData.getSessionId());
                }
                MessageContext responseMsgCtx = transportSender.createResponseMessageContext(sessionData.getMessageContext());
                SOAPEnvelope envelope = createSOAPEnvelope(response);
                responseMsgCtx.setEnvelope(envelope);
                if (log.isDebugEnabled()) {
                    log.debug("Sending response to AxisEngine.receive()");
                }
                AxisEngine.receive(responseMsgCtx);
                if (log.isDebugEnabled()) {
                    log.debug("Response sent successfully");
                }
            } catch (Exception e) {
                log.error("Error processing response for session: " + sessionData.getSessionId(), e);
                throw new RuntimeException("Error processing TCP response", e);
            }
        });
    }

    public void processErrorResponse(MessageContext msgContext, String response) throws AxisFault {
        responseProcessingExecutor.submit(() -> {
            try {
                MessageContext responseMsgCtx = transportSender.createResponseMessageContext(msgContext);
                OMElement oemResponse = generateErrorResponse(msgContext.getEnvelope().getBody().getFirstElement(),
                        response);
                SOAPEnvelope envelope = createSOAPEnvelope(oemResponse);
                responseMsgCtx.setEnvelope(envelope);
                if (log.isDebugEnabled()) {
                    log.debug("Sending response to AxisEngine.receive()");
                }
                AxisEngine.receive(responseMsgCtx);
                if (log.isDebugEnabled()) {
                    log.debug("Response sent successfully");
                }
            } catch (Exception e) {
                log.error("Error processing response for session: ", e);
                throw new RuntimeException("Error processing TCP response", e);
            }
        });
    }

    /**
     * Create SOAP envelope from response string
     */
    public SOAPEnvelope createSOAPEnvelope(String response) throws Exception {
        OMElement finalResponse = AXIOMUtil.stringToOM(response);
        SOAPFactory soapFactory = new SOAP11Factory();
        SOAPEnvelope envelope = soapFactory.getDefaultEnvelope();
        envelope.getBody().addChild(finalResponse);
        return envelope;
    }

    /**
     * Create SOAP envelope from response OMElement
     */
    public SOAPEnvelope createSOAPEnvelope(OMElement response) throws Exception {
        SOAPFactory soapFactory = new SOAP11Factory();
        SOAPEnvelope envelope = soapFactory.getDefaultEnvelope();
        envelope.getBody().addChild(response);
        return envelope;
    }

    /**
     * Create Error response
     */
    public OMElement generateErrorResponse(OMElement requestElement, String errorMessage) {
        log.debug("Starting error response generation...");
        log.debug("Input parameters - errorMessage: " + errorMessage);
        if (requestElement != null) {
            log.debug("Input requestElement: " + requestElement.toString());
        } else {
            log.debug("Input requestElement is null");
        }

        try {
            OMFactory factory = OMAbstractFactory.getOMFactory();
            OMNamespace emptyNs = factory.createOMNamespace("", "");
            OMElement response = factory.createOMElement("response", emptyNs);

            OMElement sessionIdElem = factory.createOMElement("SessionId", emptyNs);
            String sessionId = "";
            if (requestElement != null) {
                OMElement requestSessionId = requestElement.getFirstChildWithName(new QName("SessionId"));
                if (requestSessionId != null) {
                    sessionId = requestSessionId.getText();
                    log.debug("Retrieved SessionId from request: " + sessionId);
                } else {
                    log.debug("No SessionId found in request, using default: " + sessionId);
                }
            }
            sessionIdElem.setText(sessionId);
            response.addChild(sessionIdElem);

            // EventType handling
            String eventType = DEFAULT_EVENT_TYPE;
            if (requestElement != null) {
                OMElement requestEventType = requestElement.getFirstChildWithName(new QName("EventType"));
                if (requestEventType != null && !requestEventType.getText().trim().isEmpty()) {
                    eventType = requestEventType.getText();
                    log.debug("Retrieved EventType from request: " + eventType);
                } else {
                    log.debug("Using default EventType: " + eventType);
                }
            }

            OMElement eventTypeElem = factory.createOMElement("EventType", emptyNs);
            eventTypeElem.setText(eventType);
            response.addChild(eventTypeElem);

            // Event section
            OMElement event = factory.createOMElement("event", emptyNs);
            OMElement eventCode = factory.createOMElement("EventCode", emptyNs);
            eventCode.setText(EVENT_CODE);
            event.addChild(eventCode);
            response.addChild(event);
            log.debug("Added event section with code: " + EVENT_CODE);

            // Data section
            OMElement data = factory.createOMElement("data", emptyNs);

            // Error Code
            OMElement errorCodeElem = factory.createOMElement("ErrorCode", emptyNs);
            errorCodeElem.setText(ERROR_CODE);
            data.addChild(errorCodeElem);
            log.debug("Added ErrorCode: " + ERROR_CODE);

            // Error Text
            OMElement errorTextElem = factory.createOMElement("ErrorText", emptyNs);
            String finalErrorMessage = errorMessage != null ? errorMessage : "Invalid Session";
            errorTextElem.setText(finalErrorMessage);
            data.addChild(errorTextElem);
            log.debug("Added ErrorText: " + finalErrorMessage);

            // Aeon Error Code
            OMElement aeonErrorCodeElem = factory.createOMElement("AeonErrorCode", emptyNs);
            aeonErrorCodeElem.setText(AEON_ERROR_CODE);
            data.addChild(aeonErrorCodeElem);
            log.debug("Added AeonErrorCode: " + AEON_ERROR_CODE);

            // Aeon Error Text
            OMElement aeonErrorTextElem = factory.createOMElement("AeonErrorText", emptyNs);
            aeonErrorTextElem.setText(finalErrorMessage);
            data.addChild(aeonErrorTextElem);
            log.debug("Added AeonErrorText: " + finalErrorMessage);

            response.addChild(data);

            // Log the complete response
            log.debug("Generated complete error response XML:");
            log.debug(response.toString());

            return response;

        } catch (Exception e) {
            log.error("Exception occurred while generating error response", e);
            log.error("Exception details: " + e.getMessage());

            // Create basic error response in case of exception
            try {
                OMFactory factory = OMAbstractFactory.getOMFactory();
                OMNamespace emptyNs = factory.createOMNamespace("", "");
                OMElement response = factory.createOMElement("response", emptyNs);
                OMElement errorElem = factory.createOMElement("error", emptyNs);
                String fallbackError = "Error generating response: " + e.getMessage();
                errorElem.setText(fallbackError);
                response.addChild(errorElem);

                log.debug("Generated fallback error response:");
                log.debug(response.toString());

                return response;
            } catch (Exception ex) {
                log.error("Critical failure in generating fallback error response", ex);
                log.error("Critical failure details: " + ex.getMessage());
                return null;
            }
        }
    }
    
    /**
     * Shutdown the response processor
     */
    public void shutdown() {
        log.info("Shutting down ResponseProcessor");
        responseProcessingExecutor.shutdown();
    }
}
