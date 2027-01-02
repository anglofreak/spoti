mod confine;
mod signals;
mod sockets;

use metroserver::{config::Config, policy::UaPolicy, server::Server, store::Store};
use signals::{Request, Signals};
use std::{error::Error, sync::Arc};

#[tokio::main]
async fn main() -> Result<(), Box<dyn Error>> {
    tracing_subscriber::fmt()
        .json()
        .with_env_filter(
            tracing_subscriber::EnvFilter::try_from_default_env().unwrap_or_else(|_| "info".into()),
        )
        .init();
    confine::keep_memory_private();
    let config = Config::from_env()?;
    let policy = UaPolicy::load(&config.ua_policy_file)?;
    let store = Arc::new(Store::open(&config.database_file)?);
    let server = Server::new(config, store, policy);
    server.load_state().await?;
    let mut signals = Signals::listen()?;
    let listeners = sockets::listeners(server.config.port)?;
    confine::only_answer();
    for listener in listeners {
        tracing::info!(address = %listener.local_addr()?, "Server listening");
        tokio::spawn(server.clone().serve(listener));
    }
    let workers = server.spawn_background();
    while let Request::Reload = signals.next().await {
        match UaPolicy::load(&server.config.ua_policy_file) {
            Ok(policy) => {
                *server.policy.write() = Arc::new(policy);
                tracing::info!("User-Agent policy reloaded");
            }
            Err(failure) => tracing::error!(%failure, "Failed to reload User-Agent policy"),
        }
    }
    server.begin_shutdown();
    // Saying goodbye to people who do not read takes seconds. Whoever ends the program before
    // that is over must not cost the rooms anything.
    if let Err(failure) = server.save_state().await {
        tracing::error!(%failure, "State flush failed");
    }
    server.drain_clients().await;
    for worker in workers {
        worker.await?;
    }
    server.save_state().await?;
    Ok(())
}
