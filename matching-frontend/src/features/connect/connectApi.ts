import { httpClient } from '../../shared/api/httpClient';
import { ConnectStatusResponse } from '../../shared/api/types';

export async function getConnectStatusApi(): Promise<ConnectStatusResponse> {
  const res = await httpClient.get<ConnectStatusResponse>('/connect/status');
  return res.data;
}

export async function joinConnectQueueApi(
  idempotencyKey?: string
): Promise<ConnectStatusResponse> {
  const res = await httpClient.post<ConnectStatusResponse>('/connect/queue', {
    idempotencyKey: idempotencyKey || `join-${Date.now()}`,
  });
  return res.data;
}

export async function leaveConnectQueueApi(): Promise<ConnectStatusResponse> {
  const res = await httpClient.delete<ConnectStatusResponse>('/connect/queue');
  return res.data;
}

export async function acceptConnectProposalApi(params: {
  sessionId: number;
  idempotencyKey?: string;
}): Promise<ConnectStatusResponse> {
  const res = await httpClient.post<ConnectStatusResponse>(
    `/connect/${params.sessionId}/accept`,
    {
      idempotencyKey: params.idempotencyKey || `acc-${params.sessionId}`,
    }
  );
  return res.data;
}

export async function declineConnectProposalApi(params: {
  sessionId: number;
  idempotencyKey?: string;
}): Promise<ConnectStatusResponse> {
  const res = await httpClient.post<ConnectStatusResponse>(
    `/connect/${params.sessionId}/decline`,
    {
      idempotencyKey: params.idempotencyKey || `dec-${params.sessionId}`,
    }
  );
  return res.data;
}

export async function endConnectSessionApi(params: {
  sessionId: number;
  choice: 'CONTINUE_FRIEND' | 'END' | 'REPORT';
  reason?: string;
  messagesExchanged?: number;
  idempotencyKey?: string;
}): Promise<ConnectStatusResponse> {
  const res = await httpClient.post<ConnectStatusResponse>(
    `/connect/${params.sessionId}/end`,
    {
      choice: params.choice,
      reason: params.reason,
      messagesExchanged: params.messagesExchanged,
      idempotencyKey:
        params.idempotencyKey || `end-${params.sessionId}-${params.choice}`,
    }
  );
  return res.data;
}

export async function toggleConnectNotifyOptInApi(
  optIn: boolean
): Promise<ConnectStatusResponse> {
  const res = await httpClient.post<ConnectStatusResponse>('/connect/notify-opt-in', {
    optIn,
  });
  return res.data;
}
