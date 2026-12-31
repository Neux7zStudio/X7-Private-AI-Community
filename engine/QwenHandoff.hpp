#pragma once
#include "X7Engine.h"
#include <algorithm>
#include <array>
#include <chrono>
#include <cmath>
#include <cstdio>
#include <cstring>
#include <istream>
#include <stdexcept>
#include <vector>

namespace x7::handoff {
using Bytes = std::vector<uint8_t>;
using Half = _Float16;
using Matrix = std::vector<Half>;
constexpr int heads=32, dim=128, channels=8192, kv=1024, vocab=248320;
inline double clockMs() {
    return std::chrono::duration<double,std::milli>(std::chrono::steady_clock::now().time_since_epoch()).count();
}
inline void require(bool ok,const char * stage) {
    if(!ok) throw std::runtime_error(stage);
}
struct Block {
    Matrix k,v,r,s;
};

struct Prefix {
    uint32_t n=0;
    int32_t top=-1;
    std::vector<int32_t> ids;
    std::array<Block,32> layers;

    Prefix(std::istream & in,const std::vector<int> & expected) {
        in.exceptions(std::ios::badbit | std::ios::failbit);
        char magic[8];
        in.read(magic,8);
        require(!memcmp(magic,"X7Q35F16",8),"schema");
        in.read(reinterpret_cast<char *>(&n),4);
        in.read(reinterpret_cast<char *>(&top),4);
        require(n>=1 && n<=128 && n+1<expected.size() && top==expected[n],"prefix");
        ids.resize(n);
        in.read(reinterpret_cast<char *>(ids.data()),4*n);
        require(std::equal(ids.begin(),ids.end(),expected.begin()),"tokens");
        auto read=[&](Matrix & m,int count) {
            m.resize(count);
            in.read(reinterpret_cast<char *>(m.data()),count*2);
            for(auto v:m)require(std::isfinite(float(v)),"nonfinite");
        };
        for(int i=0;i<32;++i) {
            auto & b=layers[i];
            if(i%4==3){read(b.k,n*kv);read(b.v,n*kv);}
            else {read(b.r,3*channels);read(b.s,heads*dim*dim);}
        }
        require(in.peek()==EOF,"length");
    }

    // llama.cpp b13604, one M-RoPE sequence with untransposed F16 KV and F32 recurrent state.
    Bytes serialize(llama_context * ctx) const {
        Bytes out(llama_state_seq_get_size(ctx,0));
        require(out.size()==28+48*12 && llama_state_seq_get_data(ctx,out.data(),out.size(),0)==out.size(),"layout");
        out.resize(8);
        out.reserve(62500000);
        auto put=[&](auto v) {
            const size_t base=out.size();
            out.resize(base+sizeof(v));
            memcpy(out.data()+base,&v,sizeof(v));
        };
        put(1u); put(n);
        for(uint32_t i=0;i<n;++i) {
            put(i); put(1u); put(i); put(i); put(ids[i]); put(0u);
        }
        put(0u); put(8u); put(0u); put(0u);
        for(int kind=0;kind<2;++kind)for(int i=3;i<32;i+=4) {
            put(int32_t(GGML_TYPE_F16)); put(uint64_t(kv*2));
            const Matrix & m=kind?layers[i].v:layers[i].k;
            size_t base=out.size();
            out.resize(base+m.size()*2);
            memcpy(out.data()+base,m.data(),m.size()*2);
        }
        put(1u); put(n-1); put(0u);
        put(0u); put(32u);
        for(int kind=0;kind<2;++kind)for(int i=0;i<32;++i)if(i%4!=3) {
            const Matrix & m=kind?layers[i].s:layers[i].r;
            put(int32_t(GGML_TYPE_F32)); put(uint64_t(m.size()*4));
            const size_t base=out.size();
            out.resize(base+m.size()*4);
            for(size_t j=0;j<m.size();++j) {
                float value=m[kind?j:(j%3)*channels+j/3];
                memcpy(out.data()+base+j*4,&value,4);
            }
        }
        return out;
    }
};


inline int top(const float * logits) {
    for(int i=0;i<vocab;++i)require(std::isfinite(logits[i]),"logits-finite");
    return std::max_element(logits,logits+vocab)-logits;
}

struct Replay {
    llama_context * ctx;
    llama_batch_ext * batch;
    explicit Replay(llama_context * context):ctx(context),batch(llama_batch_ext_init(ctx)) {
        require(batch,"batch");
    }
    Replay(const Replay &)=delete;
    ~Replay(){llama_batch_ext_free(batch);}
    const float * process(const int * ids,int n,int pos) {
        llama_batch_ext_clear(batch);
        for(int i=0;i<n;++i) {
            auto idx=llama_batch_ext_add_token(batch,0,ids[i]);
            const llama_pos offset=pos+i;
            require(idx>=0 && llama_batch_ext_set_pos(batch,idx,&offset),"position");
        }
        require(llama_batch_ext_set_output_logits(batch,n-1,true),"outputs");
        require(!llama_process(ctx,LLAMA_PROCESS_TYPE_DECODE,batch),"decode");
        auto * logits=llama_get_logits_ith(ctx,-1);
        require(logits,"logits");
        return logits;
    }
    void clear() { llama_memory_clear(llama_get_memory(ctx),true); }

    X7HandoffResult test(const Prefix & state, const std::vector<int> & ids, double readMs) {
        X7HandoffResult result{};
        const auto t=clockMs();
        auto data=state.serialize(ctx);
        auto count=llama_state_seq_set_data(ctx,data.data(),data.size(),0);
        result.bytes=data.size();
        result.restore_ms=readMs+clockMs()-t;
        require(count==data.size() && llama_memory_seq_pos_max(llama_get_memory(ctx),0)==state.n-1,"restore");
        const int steps=ids.size()-state.n-1;
        std::vector<std::vector<float>> outputs;
        auto at=clockMs();
        int predicted=state.top;
        int correct=0;
        for(int j=0;j<steps;++j) {
            const auto * f=process(&predicted,1,state.n+j);
            predicted=top(f);
            outputs.emplace_back(f,f+vocab);
            correct+=predicted==ids[state.n+j+1];
        }
        result.decode_ms=clockMs()-at;
        result.steps=steps;
        result.correct=correct;
        clear();
        at=clockMs();
        int initial=top(process(ids.data(),state.n,0));
        result.reference_ms=clockMs()-at;
        result.first_match=initial==state.top;
        int matches=0;
        double minCos=1;
        for(int j=0;j<steps;++j) {
            const auto * f=process(ids.data()+state.n+j,1,state.n+j);
            matches+=top(f)==top(outputs[j].data());
            double xx=0,yy=0,xy=0;
            for(int i=0;i<vocab;++i) {
                double x=f[i],y=outputs[j][i];
                xx+=x*x; yy+=y*y; xy+=x*y;
            }
            require(xx>0 && yy>0,"zero");
            minCos=std::min(minCos,xy/std::sqrt(xx*yy));
        }
        result.matches=matches;
        result.cosine=minCos;
        return result;
    }
};
}
