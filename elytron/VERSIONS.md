# Elytron Subsystem Version History

This file records model and schema versions and their target WildFly releases. See git history for change details and earlier versions.

## Model Versions

| Model Version | WildFly Version |
|---------------|-----------------|
| 21.0.0        | 43.0+           |
| 20.0.0        | 42.0+           |
| 19.0.0        | 32.0+           |
| 18.0.0        | 29.0+           |
| 17.0.0        | 28.0+           |

## Schema Versions

Schema versions are maintained independently from model versions and may exist at different stability levels.

### DEFAULT Stability

| Schema Version | WildFly Version |
|----------------|-----------------|
| 19.0           | 42.0+           |
| 18.0           | 32.0+           |

### COMMUNITY Stability

| Schema Version | WildFly Version |
|----------------|-----------------|
| 20.0           | 43.0+           |
| 19.0           | 42.0+           |
| 18.0           | 32.0+           |

### PREVIEW Stability

| Schema Version | WildFly Version |
|----------------|-----------------|
| 19.0           | 43.0+           |

## Version Bump Guidelines

- Update this file when model or schema versions change; do not list individual features or their issue keys, to avoid conflicts between feature branches
- Model versions track management API changes (attributes, operations, capabilities)
- Schema versions track XML configuration format changes
- Both can be bumped independently or together
- Model version bumps require adding a `fromX()` transformer method
