package com.acme.support.domain;

import java.util.UUID;

public record AnswerCitation(UUID documentId, String documentTitle, String sectionPath,
                             int chunkIndex, String excerpt, double score, UUID documentVersionId,
                             UUID chunkId, Integer sourceNumber, String locationStatus) {
    public AnswerCitation(UUID documentId,String title,String section,int index,String excerpt,double score) {
        this(documentId,title,section,index,excerpt,score,null,null,null,null);
    }

    public AnswerCitation located(int number, String status) {
        return new AnswerCitation(documentId,documentTitle,sectionPath,chunkIndex,excerpt,score,
                documentVersionId,chunkId,number,status);
    }
}
