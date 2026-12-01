package io.projectforjob.businessapi.task;

record TaskRelation(String id, String kind, String fromTaskId, String toTaskId, String fromTitle, String toTitle,
        String fromStatus, String toStatus, int fromVersion, int toVersion, String reason) {

    enum Direction {
        INCOMING, OUTGOING
    }

    record Row(long id, String kind, long fromTaskId, long toTaskId, String fromTitle, String toTitle,
            String fromStatus, String toStatus, int fromVersion, int toVersion, String reason) {
        TaskRelation view() {
            return view(fromVersion, toVersion);
        }

        TaskRelation view(int latestFromVersion, int latestToVersion) {
            return new TaskRelation(Long.toString(id), kind, Long.toString(fromTaskId), Long.toString(toTaskId),
                    fromTitle, toTitle, fromStatus, toStatus, latestFromVersion, latestToVersion, reason);
        }
    }

    record Edge(long fromTaskId, long toTaskId) {
    }

    record Result(TaskData.Detail task, TaskData.Detail otherTask, TaskRelation relation) {
    }
}
