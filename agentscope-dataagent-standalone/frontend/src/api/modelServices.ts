import { apiFetch, getToken } from './auth';

export type ModelProvider = 'OPENAI' | 'DEEPSEEK' | 'QWEN';
export type ThinkingFormat = 'AUTO' | 'DEEPSEEK' | 'QWEN';
export type OutputProbeLimit = 32768 | 49152 | 65536;
export interface ModelTest { success: boolean; revision: number; testedAt: string; durationMs: number; message: string }
export interface ModelServiceRequest {
  revision?: number; name: string; provider: ModelProvider; baseUrl: string; endpointPath: string;
  modelName: string; apiKey: string; stream: boolean; timeoutSeconds: number; temperature: number;
  disableThinking: boolean; thinkingFormat?: ThinkingFormat | null; external: boolean;
}
export interface ModelService extends Omit<ModelServiceRequest, 'apiKey' | 'revision'> {
  id: string; revision: number; keyConfigured: boolean; updatedAt: string;
  current: boolean; pendingChanges: boolean; lastTest: ModelTest | null;
}
export interface ModelServicesView {
  services: ModelService[];
  active: { id: string | null; revision: number; name: string; modelName: string; actorId: string | null; appliedAt: string | null; external: boolean };
  history: { actorId: string; appliedAt: string; fromId: string | null; toId: string; revision: number }[];
}

const presets: Record<ModelProvider, string> = { OPENAI: '', DEEPSEEK: 'https://api.deepseek.com', QWEN: 'https://dashscope.aliyuncs.com/compatible-mode' };

/** A legacy OPENAI checkbox was stored but never sent to the gateway. */
export const hasThinkingControl = (service: ModelService) => service.disableThinking && (service.provider !== 'OPENAI' || !!service.thinkingFormat);

export function modelServiceDraft(service?: ModelService): ModelServiceRequest {
  if (!service) return {
    name: '', provider: 'OPENAI', baseUrl: '', endpointPath: '/v1/chat/completions', modelName: '', apiKey: '',
    stream: true, timeoutSeconds: 120, temperature: 0, disableThinking: false, thinkingFormat: 'AUTO', external: false,
  };
  return {
    revision: service.revision, name: service.name, provider: service.provider, baseUrl: service.baseUrl,
    endpointPath: service.endpointPath, modelName: service.modelName, apiKey: '', stream: service.stream,
    timeoutSeconds: service.timeoutSeconds, temperature: service.temperature, disableThinking: hasThinkingControl(service),
    thinkingFormat: service.thinkingFormat ?? 'AUTO', external: service.external,
  };
}

export function changeModelProvider(value: ModelServiceRequest, provider: ModelProvider): ModelServiceRequest {
  const preset = value.revision === undefined && !value.baseUrl.trim() && !value.apiKey;
  return { ...value, provider,
    ...(preset ? { baseUrl: presets[provider], external: provider !== 'OPENAI' } : {}),
    disableThinking: provider !== 'OPENAI', thinkingFormat: 'AUTO',
  };
}

async function request<T>(path = '', method = 'GET', body?: unknown, signal?: AbortSignal): Promise<T> {
  const res = await apiFetch(`/api/admin/model-services${path}`, {
    method, signal, headers: { Authorization: `Bearer ${getToken()}`, 'Content-Type': 'application/json' },
    ...(body === undefined ? {} : { body: JSON.stringify(body) }),
  });
  if (!res.ok) {
    let message = res.status === 403 ? '仅全局管理员可管理大模型服务。' : `操作失败（${res.status}），请刷新后重试。`;
    try { const error = await res.json() as { detail?: string; message?: string }; message = error.detail || error.message || message; } catch { /* Use the safe fallback. */ }
    throw new Error(message);
  }
  return res.json() as Promise<T>;
}
export const listModelServices = (signal?: AbortSignal) => request<ModelServicesView>('', 'GET', undefined, signal);
export const saveModelService = (id: string | null, body: ModelServiceRequest) => request<ModelServicesView>(id ? `/${encodeURIComponent(id)}` : '', id ? 'PUT' : 'POST', body);
export const testModelService = (service: ModelService) => request<ModelTest>(`/${encodeURIComponent(service.id)}/test`, 'POST', { revision: service.revision });
export const probeOutput = (service: ModelService, maxOutputTokens: OutputProbeLimit) => request<ModelTest>(`/${encodeURIComponent(service.id)}/probe-output`, 'POST', { revision: service.revision, maxOutputTokens });
export const activateModelService = (service: ModelService) => request<ModelServicesView>(`/${encodeURIComponent(service.id)}/activate`, 'POST', { revision: service.revision });
export const deleteModelService = (service: ModelService) => request<ModelServicesView>(`/${encodeURIComponent(service.id)}?revision=${service.revision}`, 'DELETE');
