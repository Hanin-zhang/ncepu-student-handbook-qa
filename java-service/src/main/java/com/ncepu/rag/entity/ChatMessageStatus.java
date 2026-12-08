package com.ncepu.rag.entity;

/** {@code chat_message.status}（03 §6）。只允许 PENDING → OK/REFUSED/ERROR。 */
public enum ChatMessageStatus {
    PENDING,
    OK,
    REFUSED,
    ERROR
}
