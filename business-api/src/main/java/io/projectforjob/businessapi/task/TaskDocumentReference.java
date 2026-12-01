package io.projectforjob.businessapi.task;

record TaskDocumentReference(String id, String documentId, String documentRevisionId, int revisionNo,
        String title, String purpose, String reason) {

    record Row(long id, long documentId, long documentRevisionId, int revisionNo, String title, String purpose,
            String reason) {
        TaskDocumentReference view() {
            return new TaskDocumentReference(Long.toString(id), Long.toString(documentId),
                    Long.toString(documentRevisionId), revisionNo, title, purpose, reason);
        }
    }

    record Result(TaskData.Detail task, TaskDocumentReference reference) {
    }
}
