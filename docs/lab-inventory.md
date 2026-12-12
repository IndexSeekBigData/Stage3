# Laboratory inventory

Status: the team reports **three physical computers**, sometimes only two. No hardware/network capabilities have been measured yet. Host labels below are planned logical identities, not discovered machine names.

| Property | H1 | H2 | H3 |
| --- | --- | --- | --- |
| Physical asset / real hostname | Unverified | Unverified | Unverified |
| Availability at final demonstration | Unverified | Unverified | Unverified |
| OS and version | Unverified | Unverified | Unverified |
| CPU / physical cores / logical threads | Unverified | Unverified | Unverified |
| Installed / available RAM | Unverified | Unverified | Unverified |
| Free disk / storage type | Unverified | Unverified | Unverified |
| Java / Maven versions | Unverified | Unverified | Unverified |
| PowerShell / Python versions | Unverified | Unverified | Unverified |
| IPv4 / interface / link speed | Unverified | Unverified | Unverified |
| Host-to-host connectivity / latency | Unverified | Unverified | Unverified |
| Clock source / measured offset | Unverified | Unverified | Unverified |
| Firewall / required TCP and UDP | Unverified | Unverified | Unverified |

Record the command, collection timestamp and real hostname with each observation. On Windows, Get-ComputerInfo, Get-NetAdapter, Get-NetIPAddress, Test-NetConnection and w32tm can help; permissions and available commands differ by machine. Do not publish sensitive network details beyond the lab evidence required.

Before choosing resource budgets, check two retained index generations plus backups, document copies and monitoring overhead. Separate service HTTP threads from indexing workers. The inherited configuration requires at least eight HTTP threads when a fixed nonzero pool is selected. Inventory belongs to the deployment preparation work; missing RAM/OS details do not prevent defining corpus formats now.

See [deployment profiles](architecture/deployment-profiles.md) for role placement, scaling and the two-computer fallback.

## Collection tooling

Use scripts/collect-node-inventory.ps1 on each physical host and store its raw JSON under data/lab-inventory/. See the [worker laboratory guide](deployment/worker-laboratory.md) for commands, supported collection and pending network/clock checks. The local development machine is not automatically H1; no physical host table cells have been filled from local smoke tests.
