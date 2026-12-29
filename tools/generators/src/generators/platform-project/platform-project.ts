import {
  addProjectConfiguration,
  getProjects,
  joinPathFragments,
  type Tree,
} from '@nx/devkit';
import type { PlatformProjectGeneratorSchema } from './schema';

const DOMAIN_SUBDOMAINS = {
  FE: ['APPS', 'LIBS'],
  BE: ['BFFS', 'SERVICES'],
  AI: ['RAG', 'AGENTOS'],
  DATA: ['DB'],
  UIUX: [],
  INFRA: [],
  LOCAL: [],
  QA: [],
  QUALITY: [],
  DOCS: [],
} as const;

const LANGUAGES = [
  'java',
  'go',
  'python',
  'typescript',
  'javascript',
  'sql',
  'terraform',
  'shell',
  'other',
] as const;

const PROJECT_TYPES = ['application', 'library'] as const;
const LIFECYCLES = ['deployable', 'publishable', 'internal'] as const;

function validateOptions(options: PlatformProjectGeneratorSchema): void {
  if (!/^platform-[a-z0-9]+(?:-[a-z0-9]+)*$/.test(options.name)) {
    throw new Error(
      `Invalid project name "${options.name}". Names must start with "platform-" and use lowercase kebab-case (for example: platform-core).`
    );
  }

  if (!Object.prototype.hasOwnProperty.call(DOMAIN_SUBDOMAINS, options.domain)) {
    throw new Error(`Unsupported domain "${options.domain}".`);
  }

  const allowedSubdomains = DOMAIN_SUBDOMAINS[options.domain];
  if (allowedSubdomains.length === 0) {
    if (options.subdomain) {
      throw new Error(`Domain ${options.domain} does not use a subdomain. Omit --subdomain.`);
    }
  } else if (!options.subdomain || !allowedSubdomains.includes(options.subdomain as never)) {
    throw new Error(
      `Invalid subdomain "${options.subdomain ?? ''}" for domain ${options.domain}. Allowed values: ${allowedSubdomains.join(', ')}.`
    );
  }

  if (!(LANGUAGES as readonly string[]).includes(options.language)) {
    throw new Error(`Unsupported language "${options.language}".`);
  }

  if (!(PROJECT_TYPES as readonly string[]).includes(options.projectType)) {
    throw new Error(`Unsupported projectType "${options.projectType}".`);
  }

  if (!(LIFECYCLES as readonly string[]).includes(options.lifecycle)) {
    throw new Error(`Unsupported lifecycle "${options.lifecycle}".`);
  }
}

export function platformProjectGenerator(
  tree: Tree,
  options: PlatformProjectGeneratorSchema
): void {
  validateOptions(options);

  const projects = getProjects(tree);
  if (projects.has(options.name)) {
    throw new Error(`An Nx project named "${options.name}" already exists.`);
  }

  const projectRoot = options.subdomain
    ? joinPathFragments(options.domain, options.subdomain, options.name)
    : joinPathFragments(options.domain, options.name);

  const existingEntries = tree.children(projectRoot);
  if (existingEntries.length > 0) {
    throw new Error(
      `Target directory "${projectRoot}" already contains files (${existingEntries.join(', ')}). Refusing to overwrite existing content.`
    );
  }

  const area = options.subdomain ?? 'ROOT';
  const description =
    options.description?.trim() || `${options.name} platform project`;

  addProjectConfiguration(tree, options.name, {
    root: projectRoot,
    projectType: options.projectType,
    tags: [
      `domain:${options.domain.toLowerCase()}`,
      `area:${area.toLowerCase()}`,
      `language:${options.language}`,
      `lifecycle:${options.lifecycle}`,
      `project-type:${options.projectType}`,
    ],
    targets: {},
  });

  const readmePath = joinPathFragments(projectRoot, 'README.md');
  const readme = `# ${options.name}

${description}

## Project classification

- **Domain:** ${options.domain}
- **Area:** ${area}
- **Language:** ${options.language}
- **Project type:** ${options.projectType}
- **Lifecycle:** ${options.lifecycle}

## Nx project

- **Project name:** \`${options.name}\`
- **Project root:** \`${projectRoot}\`

## Build, test and release

This generator creates the Nx project registration and this README only. Native build, test, packaging, versioning and deployment configuration must be added using the approved tooling for the selected language and project type. No build or release targets have been assumed.

## Engineering notes

Document project-specific architecture decisions, local development instructions, test strategy and operational requirements here.
`;
  tree.write(readmePath, readme);
}

export default platformProjectGenerator;