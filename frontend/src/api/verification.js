export const isInProgress = (verification) => ['PENDING', 'RUNNING'].includes(verification?.status)
