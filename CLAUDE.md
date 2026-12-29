
## Product Context and Approved Baseline

Before starting any product, architecture, research, or implementation task:

1. Read `nxworkspace.md` to understand the Nx workspace structure, project taxonomy, conventions, and commands.

2. Read `DOCS/product/platform-intelcops-product-inception-v0.2.md` to understand the approved product vision, requirements, architecture direction, and engineering principles.

3. Treat all decisions marked APPROVED in the product inception document as authoritative product constraints.

4. Do not silently change approved product decisions. If a new requirement conflicts with an approved decision, explain the conflict and request clarification.

5. Distinguish between:
   - Approved decisions
   - Baseline recommendations
   - Open decisions

6. Never assume a recommendation or open decision has been approved.

7. Do not create application projects, modify the existing Nx folder taxonomy, or start implementation unless explicitly authorized.

8. Research significant technical decisions before proposing solutions. Produce appropriate architecture decision records (ADRs) and specifications before implementation.

9. Maintain traceability between:
   - Product requirements
   - Plane work items
   - Specifications
   - Architecture decision records
   - Nx projects
   - Implementation
   - Automated tests
   - Pull requests and verification evidence

10. Follow specification-driven development and the agreed AI-DLC/AIPDLC workflows.

11. Use human approval gates for material product and architecture decisions. Never self-approve or self-merge protected changes.
