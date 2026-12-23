package com.inventrypro.hospital;

/** A kind of document that goes through an approval chain, and what happens to it at the end. */
interface Approvable {
    String type();

    void approved(long documentId);

    void rejected(long documentId);

    void returned(long documentId);

    /** Its screen. */
    String link(long documentId);
}
