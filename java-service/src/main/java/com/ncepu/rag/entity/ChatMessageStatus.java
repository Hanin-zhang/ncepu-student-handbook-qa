package com.ncepu.rag.entity;

/** {@code chat_message.status}（03 §6）。人工审核时 PENDING → REVIEWING → OK/REFUSED。 */
public enum ChatMessageStatus {
    PENDING,
    REVIEWING,
    OK,
    REFUSED,
    ERROR
}
