package com.deliverysl.luxurydelivery.order.model;

public enum OrderAction {
    CREATED,
    ACCEPT,
    REJECT,
    MARK_READY,
    ASSIGN,
    UNASSIGN,
    ACKNOWLEDGE_ASSIGNMENT,
    PICK_UP,
    DELIVER,
    CANCEL,
    REPORT_INCIDENT,
    RESOLVE_INCIDENT,
    FAIL_DELIVERY,
    DELAY,
    CONFIRM_REFUND
}
