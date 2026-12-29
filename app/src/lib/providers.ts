// The AI services the app knows (the setup and Settings → Models & providers). All speak the
// OpenAI chat API. `models`: what agents start with, the first one the account offers; kept to
// quick, cheap models that can use tools.
export interface KnownProvider {
  id: string;
  name: string;
  /** In the setup's list, where the maker's name alone says little. */
  label?: string;
  base_url: string;
  models: string[];
  /** Where a key is made ('' = needs none). */
  keys: string;
  credit?: string;
  placeholder?: string;
}

export const knownProviders: KnownProvider[] = [
  { id: 'deepseek', name: 'DeepSeek', base_url: 'https://api.deepseek.com', models: ['deepseek-flash'], keys: 'https://platform.deepseek.com/api_keys', credit: 'https://platform.deepseek.com/top_up', placeholder: 'sk-…' },
  { id: 'openai', name: 'OpenAI', base_url: 'https://api.openai.com/v1', models: ['gpt-6-luna', 'gpt-5.4-mini', 'gpt-5-mini'], keys: 'https://platform.openai.com/api-keys', placeholder: 'sk-…' },
  { id: 'gemini', name: 'Gemini', label: 'Google Gemini', base_url: 'https://generativelanguage.googleapis.com/v1beta/openai', models: ['gemini-3.8-flash', 'gemini-3.5-flash-lite', 'gemini-flash-latest'], keys: 'https://aistudio.google.com/apikey', placeholder: 'AIza…' },
  { id: 'anthropic', name: 'Claude', label: 'Claude (Anthropic)', base_url: 'https://api.anthropic.com/v1', models: ['claude-haiku-5-5', 'claude-sonnet-5-6'], keys: 'https://platform.claude.com/settings/keys', placeholder: 'sk-ant-…' },
  { id: 'openrouter', name: 'OpenRouter', label: 'OpenRouter (many models, one key)', base_url: 'https://openrouter.ai/api/v1', models: ['deepseek/deepseek-v4.1-flash', 'openrouter/auto'], keys: 'https://openrouter.ai/settings/keys', credit: 'https://openrouter.ai/settings/credits', placeholder: 'sk-or-…' },
  { id: 'xai', name: 'Grok', label: 'Grok (xAI)', base_url: 'https://api.x.ai/v1', models: ['grok-4.7', 'grok-4.3'], keys: 'https://console.x.ai', placeholder: 'xai-…' },
  { id: 'mistral', name: 'Mistral', base_url: 'https://api.mistral.ai/v1', models: ['mistral-small-latest', 'mistral-medium-latest'], keys: 'https://console.mistral.ai/api-keys' },
  { id: 'moonshot', name: 'Kimi', label: 'Kimi (Moonshot AI)', base_url: 'https://api.moonshot.ai/v1', models: ['kimi-k3.2-flash', 'kimi-k2.6'], keys: 'https://platform.kimi.ai/console/api-keys', placeholder: 'sk-…' },
  { id: 'qwen', name: 'Qwen', label: 'Qwen (Alibaba Cloud)', base_url: 'https://dashscope-intl.aliyuncs.com/compatible-mode/v1', models: ['qwen3.8-flash', 'qwen3.7-plus'], keys: 'https://modelstudio.console.alibabacloud.com/', placeholder: 'sk-…' },
  { id: 'zai', name: 'Z.ai', label: 'GLM (Z.ai)', base_url: 'https://api.z.ai/api/paas/v4', models: ['glm-5.3-flash', 'glm-5.3'], keys: 'https://z.ai/manage-apikey/apikey-list' },
  { id: 'together', name: 'Together AI', base_url: 'https://api.together.xyz/v1', models: ['zai-org/GLM-5.3-Flash', 'zai-org/GLM-5.3'], keys: 'https://api.together.ai/settings/api-keys' },
  { id: 'ollama', name: 'Ollama', label: 'Ollama (local)', base_url: 'http://localhost:11434/v1', models: ['llama3.2'], keys: '' },
];
