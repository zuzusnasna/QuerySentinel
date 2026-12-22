export const isInProgress = (job) => ['PENDING', 'RUNNING'].includes(job?.status)
