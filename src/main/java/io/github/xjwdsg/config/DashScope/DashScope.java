package io.github.xjwdsg.config.DashScope;

import com.alibaba.fastjson2.JSONArray;
import com.alibaba.fastjson2.JSONObject;
import dev.langchain4j.data.segment.TextSegment;
import dev.langchain4j.model.scoring.ScoringModel;
import lombok.extern.slf4j.Slf4j;
import okhttp3.MediaType;
import okhttp3.OkHttpClient;
import okhttp3.Request;
import okhttp3.RequestBody;
import okhttp3.Response;
import lombok.Builder;
import lombok.NoArgsConstructor;

import java.util.ArrayList;
import java.util.List;

@Slf4j
@NoArgsConstructor
@Builder
public class DashScope implements ScoringModel{
    private String apiKey;
    private String modelName;
    private static final String baseUrl = "https://dashscope.aliyuncs.com/api/v1/services/rerank/text-rerank/text-rerank";
    private static final OkHttpClient HTTP_CLIENT = new OkHttpClient();
    public DashScope(String apiKey, String modelName) {
        this.apiKey = apiKey;
        this.modelName = modelName;
    }
    @Override
    public dev.langchain4j.model.output.Response<List<Double>> scoreAll(List<TextSegment> list, String s) {
        List<String> documents  = list.stream().map(TextSegment::text).toList();
        JSONObject input = new JSONObject();
        input.put("query", s);
        input.put("documents", documents);
        JSONObject parameters = new JSONObject();
        parameters.put("return_documents", true);
        // 强制模型返回所有文档的得分
        parameters.put("top_n", documents.size());
        JSONObject requestBody = new JSONObject();
        requestBody.put("model",modelName);
        requestBody.put("input",input);
        requestBody.put("parameters",parameters);
        Request request = new Request.Builder()
                .url(baseUrl)
                .header("Authorization", "Bearer "+apiKey)
                .header("Content-Type", "application/json")
                .post(RequestBody.create(
                        requestBody.toJSONString(),
                        MediaType.parse("application/json")
                ))
                .build();
        try(Response response = HTTP_CLIENT.newCall(request).execute()){
            if(!response.isSuccessful()){
                throw new RuntimeException("DashScope rerank request failed: " + response.code() + " " + response.message());
            }
            if (response.body() == null) {
                throw new RuntimeException("DashScope rerank response body is empty");
            }
            String respJson = response.body().string();
            JSONObject resp = JSONObject.parseObject(respJson);
            JSONObject output = resp.getJSONObject("output");
            JSONArray results = output == null ? null : output.getJSONArray("results");
            // LangChain4j  scores.size() == list.size();
            List<Double> scores = new ArrayList<>(list.size());
            for (int i = 0; i < list.size(); i++) {
                scores.add(0.0D);
            }
            if (results != null) {
                for (Object entry  : results) {
                    if (!(entry instanceof JSONObject result)) {
                        continue;
                    }
                    Integer index = result.getInteger("index");
                    Double score = result.getDouble("relevance_score");
                    if (score == null) {
                        score = result.getDouble("score");
                    }
                    if (index != null && score != null && index >= 0 && index < scores.size()) {
                        scores.set(index, score);
                    }
                }
            }
            return dev.langchain4j.model.output.Response.from(scores);
        }catch (Exception e){
            // 带堆栈记录 rerank 调用失败，再向上抛出
            log.error("DashScope rerank 调用失败", e);
            throw new RuntimeException(e);
        }
    }
}
