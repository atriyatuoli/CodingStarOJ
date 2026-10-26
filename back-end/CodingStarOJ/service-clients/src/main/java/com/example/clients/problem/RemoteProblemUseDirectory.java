package com.example.clients.problem;

import com.example.common.exception.BusinessException;
import com.example.common.problem.ProblemUseDirectory;
import com.example.common.properties.ProblemServiceProperties;
import com.example.pojo.dto.ProblemUseCommand;
import com.example.pojo.vo.ProblemUseReceipt;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.cloud.client.loadbalancer.LoadBalancerClient;
import org.springframework.context.annotation.Primary;
import org.springframework.stereotype.Service;
import tools.jackson.databind.ObjectMapper;

/** Only explicit journal retries replay commands; the HTTP transport never retries a POST. */
@Service
@Primary
@ConditionalOnProperty(name = "problem-service.use-http-enabled", havingValue = "true")
public class RemoteProblemUseDirectory implements ProblemUseDirectory {
    private final ProblemHttpTransport transport;

    public RemoteProblemUseDirectory(ProblemServiceProperties properties, ObjectMapper json, LoadBalancerClient loadBalancer) {
        transport = new ProblemHttpTransport(properties, json, loadBalancer);
    }

    @Override public ProblemUseReceipt prepare(Long contestId, ProblemUseCommand command) { return exchange(contestId, command, "prepare"); }
    @Override public ProblemUseReceipt commit(Long contestId, ProblemUseCommand command) { return exchange(contestId, command, "commit"); }
    @Override public ProblemUseReceipt abort(Long contestId, ProblemUseCommand command) { return exchange(contestId, command, "abort"); }

    private ProblemUseReceipt exchange(Long contestId, ProblemUseCommand command, String action) {
        if (contestId == null || contestId <= 0 || command == null) throw new BusinessException(400,"INVALID_PROBLEM_USE_COMMAND");
        var receipt = transport.exchange("/internal/v1/problem-uses/"+contestId+"/"+action, true, command, ProblemUseReceipt.class);
        if (receipt == null || !command.operationId().equals(receipt.operationId()) || command.version() != receipt.version()
                || receipt.outcome() == null || (receipt.outcome() == ProblemUseReceipt.Outcome.REJECTED
                    && !"CONTEST_PROBLEM_NOT_READY".equals(receipt.error()))) {
            throw ProblemHttpTransport.unavailable();
        }
        return receipt;
    }
}
