import { getProjects, type Tree } from '@nx/devkit';
import { createTreeWithEmptyWorkspace } from '@nx/devkit/testing';
import {
  platformProjectGenerator,
} from './platform-project';
import type { PlatformProjectGeneratorSchema } from './schema';

describe('platform-project generator', () => {
  let tree: Tree;

  const baseOptions: PlatformProjectGeneratorSchema = {
    name: 'platform-core',
    domain: 'BE',
    subdomain: 'SERVICES',
    language: 'java',
    projectType: 'application',
    lifecycle: 'deployable',
    description: 'Core platform backend service',
  };

  beforeEach(() => {
    tree = createTreeWithEmptyWorkspace();
  });

  it('creates a project in the requested custom folder', () => {
    platformProjectGenerator(tree, baseOptions);

    const project = getProjects(tree).get('platform-core');
    expect(project).toBeDefined();
    expect(project?.root).toBe('BE/SERVICES/platform-core');
    expect(project?.projectType).toBe('application');
    expect(project?.tags).toEqual(
      expect.arrayContaining([
        'domain:be',
        'area:services',
        'language:java',
        'lifecycle:deployable',
        'project-type:application',
      ])
    );
    expect(
      tree.exists('BE/SERVICES/platform-core/README.md')
    ).toBe(true);
  });

  it('creates a frontend library under FE/LIBS', () => {
    platformProjectGenerator(tree, {
      ...baseOptions,
      name: 'platform-design-system',
      domain: 'FE',
      subdomain: 'LIBS',
      language: 'typescript',
      projectType: 'library',
      lifecycle: 'publishable',
    });

    const project = getProjects(tree).get('platform-design-system');
    expect(project?.root).toBe('FE/LIBS/platform-design-system');
    expect(project?.projectType).toBe('library');
  });

  it('supports domains without a subdomain', () => {
    platformProjectGenerator(tree, {
      name: 'platform-qa-automation',
      domain: 'QA',
      language: 'typescript',
      projectType: 'application',
      lifecycle: 'internal',
    });

    const project = getProjects(tree).get('platform-qa-automation');
    expect(project?.root).toBe('QA/platform-qa-automation');
    expect(project?.tags).toContain('area:root');
  });

  it('rejects names that do not use the platform- prefix', () => {
    expect(() =>
      platformProjectGenerator(tree, {
        ...baseOptions,
        name: 'core-service',
      })
    ).toThrow(/must start with "platform-"/);
  });

  it('rejects a subdomain that does not belong to its domain', () => {
    expect(() =>
      platformProjectGenerator(tree, {
        ...baseOptions,
        subdomain: 'RAG',
      })
    ).toThrow(/Invalid subdomain/);
  });

  it('requires a subdomain for domains that define subdomains', () => {
    expect(() =>
      platformProjectGenerator(tree, {
        name: 'platform-core',
        domain: 'BE',
        language: 'java',
        projectType: 'application',
        lifecycle: 'deployable',
      })
    ).toThrow(/Invalid subdomain/);
  });

  it('rejects a subdomain for a root-only domain', () => {
    expect(() =>
      platformProjectGenerator(tree, {
        ...baseOptions,
        domain: 'QA',
        subdomain: 'SERVICES',
      })
    ).toThrow(/does not use a subdomain/);
  });

  it('rejects duplicate Nx project names', () => {
    platformProjectGenerator(tree, baseOptions);

    expect(() =>
      platformProjectGenerator(tree, {
        ...baseOptions,
        domain: 'FE',
        subdomain: 'APPS',
      })
    ).toThrow(/already exists/);
  });

  it('does not overwrite a non-empty target directory', () => {
    tree.write(
      'BE/SERVICES/platform-core/keep.txt',
      'existing user content'
    );

    expect(() => platformProjectGenerator(tree, baseOptions)).toThrow(
      /Refusing to overwrite existing content/
    );
    expect(
      tree.read('BE/SERVICES/platform-core/keep.txt', 'utf-8')
    ).toBe('existing user content');
  });
});