# ourcar-shop-inventory-service

Serviço de catálogo e estoque de veículos em Java 21.<br>
Gerencia cadastro, edição, disponibilidade, reserva, confirmação de venda e liberação. <br>
O Inventory responde à SAGA sem acessar credenciais SMTP.<br>
O Orchestrator solicita o aviso de retirada após as confirmações de estoque e pedido.

## Stack e dependências

| Dependência | Finalidade |
| --- | --- |
| Spring Boot 3.5.16 / starter-web | API REST e servidor |
| starter-validation | Validação dos contratos |
| starter-oauth2-resource-server | Validação de JWT e autorização por grupo |
| AWS SDK v2 SQS e STS | Consumo e publicação no SQS usando credenciais da role IRSA |
| starter-data-jpa | Repositórios, Hibernate, transações e optimistic locking |
| PostgreSQL JDBC | Conexão com PostgreSQL |
| Liquibase | Versionamento do schema por migrations SQL |
| springdoc-openapi-starter-webmvc-ui 2.10.1 | OpenAPI e Swagger UI |
| starter-test | JUnit, AssertJ, Mockito e MockMvc |
| ArchUnit 1.4.1 | Verificação automática das dependências entre camadas |
| Testcontainers PostgreSQL/JUnit | Testes de integração opcionais com PostgreSQL real |

As versões transitivas são gerenciadas pelo parent do Spring Boot.
A linha springdoc foi selecionada conforme as [notas oficiais de versão](https://github.com/springdoc/springdoc-openapi/releases).


## Regras e decisões

- `vehicle_model`: UUID gerado pelo serviço, marca, modelo e ano.
  Unicidade de `(brand, model, year)`.
- `vehicle_unit`: UUID, referência obrigatória ao modelo, placa única, cor,
  preço positivo, status `AVAILABLE` e versão inicial zero.
- Cadastro de modelo e de unidade são operações independentes. O modelo deve existir.
- `LicensePlate` segue o código solicitado: remove caracteres não alfanuméricos,
  converte para maiúsculas, aceita placa tradicional ou Mercosul.
  Usa `Locale.ROOT` para normalização estável. Persiste `ABC1234`;
  apresenta também `ABC-1234` em `formattedLicensePlate`.
- `Price` usa `BigDecimal`, exige valor maior que zero e representação exata
  em `NUMERIC(19,2)`, sem arredondar valores silenciosamente.
- Status, UUID e versão são definidos pelo serviço, não são campos dos requests.
- Edição e comandos de estoque bloqueiam a mesma linha com lock pessimista. A entidade JPA mantém o `@Version`.
- Apenas unidades `AVAILABLE` aceitam edição. Ao mudar marca, modelo e ano, o serviço localiza ou cria a combinação pela chave única e altera o `modelId` da unidade.
- Consultas paginadas começam na página 0, com tamanho padrão 20 e máximo 100. Listas com filtro de status ordenam por `price ASC, id ASC`. A consulta sem status mantém ordem por ID. Os modelos da página são carregados em lote.
- A reserva congela o preço e vincula a unidade ao `sagaId` e ao `orderId`. A confirmação e a liberação conferem o vínculo. Uma compensação antecipada impede a reserva tardia. A liberação de `SOLD` requer autorização de compensação no comando.
- Inbox, alteração de estoque e resposta pendente são gravadas no mesmo commit. O consumidor exclui a mensagem do SQS após o commit. O publicador reusa o envelope e o `messageId` persistidos em caso de retry.

## Comandos Make

Execute na raiz do projeto com GNU Make instalado.

| Comando | O que faz |
| --- | --- |
| `make build` | Compila, roda os testes padrão e gera o JAR em `target/`. |
| `make run` | Sobe a API localmente com Maven. Requer um PostgreSQL já em execução. |
| `make up` | Constrói a imagem da API e sobe a API e o PostgreSQL em segundo plano com Docker Compose. |

`make build` e `make run` usam Maven e JDK 21. Para conectar `make run` a um
banco com configuração diferente da padrão, exporte `DB_URL`, `DB_USERNAME`
e `DB_PASSWORD` no terminal antes de executar o comando.

## Executar com Docker Compose

Na raiz do projeto, suba a API e o PostgreSQL 17 Alpine:

```powershell
docker compose up --build -d
docker compose logs -f app
```

A API fica em `http://localhost:8080` após o Spring Boot concluir a inicialização.
O Compose aguarda o PostgreSQL aceitar conexões antes de iniciar a API.
O volume `vehicle_inventory_data` persiste os dados ao executar `docker compose down`.

- Swagger UI: http://localhost:8080/swagger-ui.html

O Liquibase aplica as migrations no startup.

## Rotas e exemplos

| Método | Rota | Resultado |
| --- | --- | --- |
| POST | /api/v1/vehicle-models | Cadastra modelo (201 + Location) |
| GET | /api/v1/vehicle-models/{id} | Consulta modelo |
| GET | /api/v1/vehicle-models?page=0&size=20 | Lista modelos |
| POST | /api/v1/vehicle-units | Cadastra unidade (201 + Location) |
| GET | /api/v1/vehicle-units/{id} | Consulta unidade |
| PATCH | /api/v1/vehicle-units/{id} | Edita cor, preço ou modelo de uma unidade disponível |
| GET | /api/v1/vehicle-units?status=AVAILABLE | Lista disponíveis por preço crescente |
| GET | /api/v1/vehicle-units?status=SOLD | Lista vendidas por preço crescente |

Os filtros opcionais `status`, `modelId` e `licensePlate` são cumulativos. A resposta inclui marca, modelo, ano, cor, preço, placa e status. No PATCH, envie pelo menos um campo. Para reatribuir o modelo, envie `brand`, `model` e `year` juntos.

Envie o JWT de acesso no cabeçalho `Authorization: Bearer <token>`. <br>
Cadastro e edição exigem `ADMIN`, consultas exigem `ADMIN` ou `CUSTOMER`.


No perfil `local`, o SQS fica desativado.<br>
Faça login no Register e use o access token com a mesma `AUTH_LOCAL_JWT_SECRET` nos dois serviços.

## Produção AWS

| Variável | Valor |
| --- | --- |
| `SPRING_PROFILES_ACTIVE` | `prod` |
| `AWS_REGION` | Região das filas |
| `AUTH_ISSUER`, `AUTH_JWKS_URI` | Emissor e endereço interno do JWKS do Register. A audiência padrão é `ourcar-shop-api`. |
| `DB_HOST`, `DB_PASSWORD` | DNS do RDS e senha do usuário do Inventory |
| `DB_SSL_ROOT_CERT` | Caminho do bundle CA do RDS montado no contêiner |
| `DB_PORT`, `DB_USERNAME` | Padrões `5432` e `inventory_user` |
| `INVENTORY_COMMAND_QUEUE_URL` | URL de `vehicle-inventory-command-queue` |
| `ORCHESTRATOR_COMMAND_QUEUE_URL` | URL de `orchestrator-command-queue` |

O perfil `prod` conecta ao banco `ourcar_shop_inventory_db` com `sslmode=verify-full`. A ServiceAccount do EKS usa a role IRSA do Inventory para consumo e publicação no SQS. O SDK usa as credenciais temporárias do pod.

Listagens retornam `items`, `page`, `size`, `totalElements` e `totalPages`.
Erros usam `ProblemDetail`: 400 para entrada inválida, 404 para recurso ausente
e 409 para conflito de integridade ou versão. Erros de validação incluem `errors`
por campo. Detalhes SQL não são expostos.

## Testes de integração

Com Docker disponível:

```bash
mvn -B -ntp -Pintegration clean verify
```

O Testcontainers cria um PostgreSQL 17 isolado. O perfil valida migrations, constraints, paginação por preço, reatribuição concorrente de modelo, reserva concorrente, compensação fora de ordem e reentrega idempotente dos comandos.

## JaCoCo e SonarQube Cloud

O comando acima reúne a cobertura dos testes unitários e do `VehicleInventoryIT`. Abra `target/site/jacoco/index.html` para consultar o relatório local. O scanner importa `target/site/jacoco/jacoco.xml`.


## Publicação

Cada push na `main` inicia o [CI/CD](.github/workflows/cd.yml). O job `verify` chama o CI para o commit integrado. Testes com falha, token ausente, reprovação do Quality Gate ou espera superior a 300 segundos pelo Sonar bloqueiam o job `publish`.

O CD monta a imagem com o JAR validado na mesma execução, usando o estágio `verified`. Se a tag imutável do commit já existir no ECR, o CD reutiliza a imagem. O build local com `docker build .` continua compilando o código-fonte.

Execute `ci.yml` manualmente na `main` para atualizar a análise sem publicar. A execução manual de `cd.yml` valida antes de publicar no ECR. Desmarque `deploy_to_eks` para pular a atualização do EKS.
