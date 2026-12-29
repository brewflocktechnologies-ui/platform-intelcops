export type PlatformDomain =
  | 'FE'
  | 'BE'
  | 'AI'
  | 'DATA'
  | 'UIUX'
  | 'INFRA'
  | 'LOCAL'
  | 'QA'
  | 'QUALITY'
  | 'DOCS';

export type PlatformSubdomain =
  | 'APPS'
  | 'LIBS'
  | 'BFFS'
  | 'SERVICES'
  | 'RAG'
  | 'AGENTOS'
  | 'DB';

export type PlatformLanguage =
  | 'java'
  | 'go'
  | 'python'
  | 'typescript'
  | 'javascript'
  | 'sql'
  | 'terraform'
  | 'shell'
  | 'other';

export type PlatformProjectType = 'application' | 'library';
export type PlatformLifecycle = 'deployable' | 'publishable' | 'internal';

export interface PlatformProjectGeneratorSchema {
  name: string;
  domain: PlatformDomain;
  subdomain?: PlatformSubdomain;
  language: PlatformLanguage;
  projectType: PlatformProjectType;
  lifecycle: PlatformLifecycle;
  description?: string;
}