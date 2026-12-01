# Autenticação Node → Spring

Configure `INTERNAL_API_SHARED_KEY` com o mesmo valor privado nos dois processos
(ao menos 32 bytes UTF-8, sem espaços nas extremidades). Não há valor padrão.
O Spring recusa inicialização sem a chave; o cliente Node recusa chamadas sem ela.
O Spring não carrega `.env` automaticamente: exporte as variáveis no ambiente.

No Node, configure também `SPRING_BACKEND_URL` com a origem do serviço, por exemplo
`http://127.0.0.1:8081`. Use HTTPS para tráfego entre máquinas em produção.

```javascript
const { requestSpring } = require('./src/integrations/springBackendClient');
const response = await requestSpring('/internal/escolas/1');
// response.status e await response.json() são tratados pelo service chamador.
```

O cliente aceita somente caminhos `/internal/**`, não segue redirects e tem
timeout de 15 segundos. JSON é serializado uma única vez em UTF-8.

Cada chamada utiliza `X-Internal-Timestamp` (Unix em segundos),
`X-Internal-Request-Id` (UUID novo gerado pelo Node) e
`X-Internal-Signature` (HMAC-SHA256 em hexadecimal). A mensagem canônica é:

```text
MÉTODO_EM_MAIÚSCULAS\n
PATH_E_QUERY_RAW\n
TIMESTAMP\n
REQUEST_ID\n
SHA256_HEXADECIMAL_DO_BODY
```

As cinco linhas são unidas por um único LF, sem LF final. O hash também é
calculado para body vazio. Path e query precisam corresponder exatamente à URL
enviada. A chave não é enviada na requisição e não aparece em assets do frontend.

O filtro valida antes dos controllers e compara a assinatura com
`MessageDigest.isEqual`. Falhas retornam 401 genérico. A janela é de 60 segundos
para passado/futuro: mantenha os relógios sincronizados. IDs aceitos ficam em um
cache em memória por 121 segundos (duas janelas de 60 segundos, mais um segundo
para o limite inclusivo), incluindo chamadas que retornem erros de negócio.
A reserva é atômica: repetir um UUID retorna 401, inclusive em chamadas concorrentes.
O cache aceita no máximo 10.000 IDs; quando cheio, rejeita novas chamadas com 401
sem descartar IDs ainda válidos. Entradas expiradas são removidas a cada segundo
e antes de cada reserva, usando tempo monotônico. Assinaturas inválidas não ocupam o cache.
O cache é local à instância e é perdido no reinício; múltiplas instâncias não compartilham IDs.
Bodies são limitados a 100 KiB. `/health` permanece público.

Essa autenticação identifica o serviço chamador. As capacidades e o escopo do
administrador continuam sendo responsabilidade do Node; a assinatura não
substitui RBAC. Não foram adicionados endpoints públicos Node ou operações de escrita.
