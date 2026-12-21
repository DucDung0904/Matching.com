/**
 * Kiểu dữ liệu TypeScript khớp 100% với các DTO Java của Spring Boot Backend và Peer Agent.
 */

export type Gender = 'MALE' | 'FEMALE' | 'OTHER' | 'ALL';

export type RelationshipGoal =
  | 'SERIOUS_DATING'
  | 'LONG_TERM'
  | 'CASUAL'
  | 'FRIENDSHIP';

export interface InterestItemDto {
  id: number;
  code: string;
  nameVi: string;
  category: string;
}

export interface RelationshipGoalOptionDto {
  code: RelationshipGoal;
  labelVi: string;
}

export interface QuestionOptionDto {
  value: number;
  labelVi: string;
}

export interface QuestionDefinitionDto {
  code: string;
  titleVi: string;
  promptVi: string;
  options: QuestionOptionDto[];
}

export interface ProfileCatalogResponse {
  interests: InterestItemDto[];
  relationshipGoals: RelationshipGoalOptionDto[];
  questions: QuestionDefinitionDto[];
}

export interface PreferenceDto {
  preferredGender: Gender;
  minAge: number;
  maxAge: number;
  relationshipGoal: RelationshipGoal;
}

export interface QuestionAnswerDto {
  questionCode: string;
  answerValue: number;
  importanceWeight: number;
}

export interface ExtendedProfileDto {
  userId: number;
  username: string;
  displayName: string;
  age: number;
  gender: Gender;
  bio: string | null;
  avatarUrl: string | null;
  interestCodes: string[];
  selectedInterests: InterestItemDto[];
  preferences: PreferenceDto;
  questionnaireAnswers: QuestionAnswerDto[];
  profileCompletionPercent: number;
  missingCompletionHints: string[];
  responseRate: number;
  lastOnlineAt: string;
  photoUrls?: string[];
}

export interface UpdateExtendedProfileRequest {
  displayName: string;
  age: number;
  gender: Gender;
  bio?: string;
  avatarUrl?: string;
  interestCodes: string[];
  preferences: PreferenceDto;
  questionnaireAnswers: QuestionAnswerDto[];
  photoUrls?: string[];
}

export interface SafetyActionRequest {
  targetUserId: number;
  reason?: string;
}

export interface BlockedUserDto {
  targetUserId: number;
  targetUsername: string;
  targetDisplayName: string;
  actionType: string;
  reason: string | null;
  createdAt: string;
}

export interface MatchReasonDto {
  code: string;
  labelVi: string;
  contribution: number;
}

export type DailyPickStatus = 'PENDING' | 'VIEWED' | 'LIKED' | 'SKIPPED';

export interface DailyPickCardDto {
  pickId: number;
  rankOrder: number;
  explorationSlot: boolean;
  status: DailyPickStatus;
  skipReason: string | null;
  compatibilityScore: number;
  compatibilityPercent: number;
  pAToB: number;
  pBToA: number;
  algoVersion: string;
  featureBreakdown: Record<string, number>;
  reasons: MatchReasonDto[];
  candidateUserId: number;
  candidateUsername: string;
  displayName: string;
  age: number;
  gender: Gender;
  relationshipGoal: RelationshipGoal;
  relationshipGoalLabelVi: string;
  bio: string | null;
  avatarUrl: string | null;
  sharedInterestsVi: string[];
  allInterestsVi: string[];
  online: boolean;
  peerNode: PeerNodeDto | null;
  photoUrls?: string[];
}

export interface TodayRecommendationsResponse {
  pickDate: string;
  maxDailyPicks: number;
  totalAllocatedToday: number;
  viewedOrActedCount: number;
  remainingPendingCount: number;
  nextBatchAt: string;
  secondsUntilNextBatch: number;
  algoVersion: string;
  emptyStateReason: string | null;
  picks: DailyPickCardDto[];
}

export interface RecommendationActionRequest {
  action: 'VIEW' | 'LIKE' | 'SKIP';
  dwellMs?: number;
  skipReason?: string;
  idempotencyKey?: string;
}

export interface RecommendationActionResponse {
  pickId: number;
  candidateUserId: number;
  status: DailyPickStatus;
  matched: boolean;
  match: MatchDto | null;
  viewedOrActedCount: number;
  totalAllocatedToday: number;
}

export type ConnectUserState =
  | 'IDLE'
  | 'QUEUED'
  | 'PROPOSED'
  | 'CONNECTED'
  | 'ENDED'
  | 'TIMEOUT';

export interface PartnerSummaryDto {
  userId: number;
  username: string;
  displayName: string;
  age: number;
  gender: Gender;
  relationshipGoal: RelationshipGoal;
  relationshipGoalLabelVi: string;
  avatarUrl: string | null;
  bio: string | null;
  sharedInterestsVi: string[];
  peerNode: PeerNodeDto | null;
}

export interface ConnectSessionViewDto {
  sessionId: number;
  status: 'PROPOSED' | 'CONNECTED' | 'ENDED' | 'CANCELLED' | 'EXPIRED';
  compatibilityScore: number;
  compatibilityPercent: number;
  commonReasons: MatchReasonDto[];
  myAccepted: boolean;
  partnerAccepted: boolean;
  myEndChoice: string | null;
  partnerEndChoice: string | null;
  endReason: string | null;
  remainingAcceptSeconds: number;
  connectedDurationSeconds: number;
  mutualMatchCreated: boolean;
  createdMatch: MatchDto | null;
  partner: PartnerSummaryDto | null;
}

export interface ConnectStatusResponse {
  userState: ConnectUserState;
  accumulatedWaitSeconds: number;
  maxWaitSeconds: number;
  currentDynamicThreshold: number;
  onlineUsersCount: number;
  queuedUsersCount: number;
  notifyWhenAvailableOptIn: boolean;
  statusMessage: string | null;
  activeSession: ConnectSessionViewDto | null;
}

export interface ConnectWebSocketEventDto {
  eventId: string;
  eventType:
    | 'PROPOSED'
    | 'ACCEPTED'
    | 'CANCELLED'
    | 'STARTED'
    | 'ENDED'
    | 'QUEUE_TIMEOUT'
    | 'AVAILABLE_NOTIFICATION';
  timestamp: string;
  statusSnapshot: ConnectStatusResponse;
}

export interface QueueStatsBroadcastDto {
  eventId: string;
  onlineUsersCount: number;
  queuedUsersCount: number;
  timestamp: string;
}

export interface ApiErrorResponse {
  status: number;
  error: string;
  message: string;
  path: string;
  timestamp: string;
  validationErrors?: Record<string, string> | null;
}

export interface PeerNodeDto {
  userId: number;
  username: string;
  lanIp: string;
  tcpChatPort: number;
  tcpFilePort: number;
  udpPeerPort: number;
  wsBridgePort: number;
  online: boolean;
  lastHeartbeatAt: string;
}

export interface ProfileDto {
  userId: number;
  username: string;
  displayName: string;
  age: number;
  gender: Gender;
  interestedIn: Gender;
  bio: string | null;
  interests: string[];
  avatarUrl: string | null;
  compatibilityScore: number | null;
  peerNode: PeerNodeDto | null;
  compatibilityBreakdown?: Record<string, number> | null;
  photoUrls?: string[];
}

export interface UpdateProfileRequest {
  displayName: string;
  age: number;
  gender: Gender;
  interestedIn: Gender;
  bio?: string;
  interests?: string;
  avatarUrl?: string;
}

export interface RegisterRequest {
  username: string;
  email: string;
  password: string;
  displayName: string;
  age: number;
  gender: Gender;
  interestedIn: Gender;
  bio?: string;
  interests?: string;
  avatarUrl?: string;
}

export interface LoginRequest {
  username: string;
  password: string;
}

export interface AuthResponse {
  token: string;
  userId: number;
  username: string;
  email: string;
  profile: ProfileDto;
}

export interface DiscoveryFilterParams {
  minAge?: number;
  maxAge?: number;
  gender?: Gender;
  interest?: string;
}

export interface SwipeRequest {
  targetUserId: number;
  liked: boolean;
}

export interface MatchDto {
  matchId: number;
  matchedAt: string;
  partnerProfile: ProfileDto;
  partnerPeer: PeerNodeDto | null;
}

export interface SwipeResponse {
  targetUserId: number;
  liked: boolean;
  matched: boolean;
  match: MatchDto | null;
}

export type DeliveryState =
  | 'SENDING'
  | 'DELIVERED_P2P'
  | 'DELIVERED_CLOUD'
  | 'QUEUED_OFFLINE'
  | 'EXPIRED';

export type ServerSyncState = 'UNSYNCED' | 'SYNCED' | 'EXPIRED' | 'FAILED_PERMANENT';

export interface ChatMessageItem {
  id: string;
  serverId?: number;
  conversationId?: number;
  fromMe: boolean;
  content: string;
  time: string;
  sentAt?: number;
  deliveryState?: DeliveryState;
  syncState?: ServerSyncState;
  fileUrl?: string;
  fileName?: string;
  isImage?: boolean;
  sha256?: string;
  mediaRef?: string;
  mediaMime?: string;
  mediaSize?: number;
}

export interface ChatClientConfigDto {
  enabled: boolean;
  agentBatchIntervalMs: number;
  agentBatchSize: number;
  maxBatchSize: number;
  maxBodyLength: number;
  historyDefaultLimit: number;
  retentionDays: number;
  offlineTtlDays: number;
}

export interface ServerChatMessageDto {
  id: number;
  conversationId: number;
  senderId: number;
  partnerUserId: number;
  clientMsgId: string;
  type: number;
  body: string;
  mediaRef: string | null;
  mediaSize: number | null;
  mediaMime: string | null;
  mediaSha256: string | null;
  sentAtEpochMs: number;
  createdAt: string;
}

export interface ConversationSummaryDto {
  conversationId: number;
  partnerUserId: number;
  partnerUsername: string;
  partnerDisplayName: string;
  partnerAge: number | null;
  partnerAvatarUrl: string | null;
  lastMessageId: number | null;
  lastMessageAtEpochMs: number | null;
  myLastReadMessageId: number;
  partnerLastReadMessageId: number;
  myDeliveredMessageId: number;
  partnerDeliveredMessageId: number;
  unreadCount: number;
}

export interface KeysetHistoryResponseDto {
  conversationId: number;
  partnerUserId: number;
  messages: ServerChatMessageDto[];
  nextBeforeId: number | null;
  hasMore: boolean;
  myLastReadMessageId: number;
  partnerLastReadMessageId: number;
  myDeliveredMessageId: number;
  partnerDeliveredMessageId: number;
  unreadCount: number;
}

export interface SyncAckRequestDto {
  conversationId: number;
  deliveredMessageId?: number;
  readMessageId?: number;
}

export interface SyncMessageItemDto {
  clientMsgId: string;
  targetUserId: number;
  conversationId?: number | null;
  type: number;
  body: string;
  mediaRef?: string | null;
  mediaSize?: number | null;
  mediaMime?: string | null;
  mediaSha256?: string | null;
  sentAtEpochMs: number;
}

export interface ChatSyncUploadResponseDto {
  acceptedClientMsgIds: string[];
  acceptedItems: Array<{
    clientMsgId: string;
    serverId: number;
    conversationId: number;
  }>;
  rejectedItems: Array<{
    clientMsgId: string;
    code: string;
    reason: string;
  }>;
  newlyInsertedCount: number;
  duplicateIgnoredCount: number;
}

export interface ChatSyncPullResponseDto {
  messages: ServerChatMessageDto[];
  nextSinceId: number;
  hasMore: boolean;
  expiredNotifications: Array<{
    serverId: number;
    conversationId: number;
    recipientUserId: number;
    clientMsgId: string;
    sentAtEpochMs: number;
    expiredAtEpochMs: number;
  }>;
}

export interface MediaUploadResponseDto {
  mediaRef: string;
  conversationId: number;
  originalFilename: string;
  mimeType: string;
  sizeBytes: number;
  sha256: string;
}

export interface FileTransferProgress {
  transferId: string;
  direction: 'OUTGOING' | 'INCOMING';
  partnerUserId: number;
  fileName: string;
  chunkIndex: number;
  totalChunks: number;
  fileSize: number;
  percent: number;
  speedKBps: number;
  status: 'TRANSFERRING' | 'PAUSED' | 'COMPLETED' | 'CANCELLED' | 'FAILED';
  message: string;
  sha256?: string;
}
